package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** One bounded quantum. A fresh instance/JVM resumes the same private inventory and canonical records. */
public final class NasProjectIntakeProcessor {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(NasProjectIntakeProcessor.class);
    private static final ScheduledThreadPoolExecutor HEARTBEATS=heartbeats();
    private final NasInitializationApplicationService initialization;
    private final NasInitializationRepository runs;
    private final NasIntakeInventoryRepository inventory;
    private final AssetPathMappingRepository mappings;
    private final NasProjectRootScanner scanner;
    private final ResumableNasInventoryReader reader;
    private final NasIntakeCanonicalPublisher publisher;
    private final NasGenerationContentSafetyVerifier safety;
    private final StorageMigrationApplicationService objects;
    private final StorageService storage;
    private final ObjectMapper mapper;
    private final Path temporary;
    private final int pageSize;
    private final FileWorkGate gate;
    private boolean sourceRefreshEnabled;

    public NasProjectIntakeProcessor(NasInitializationApplicationService initialization,NasInitializationRepository runs,
        NasIntakeInventoryRepository inventory,AssetPathMappingRepository mappings,NasProjectRootScanner scanner,
        ResumableNasInventoryReader reader,NasIntakeCanonicalPublisher publisher,NasGenerationContentSafetyVerifier safety,
        StorageMigrationApplicationService objects,StorageService storage,ObjectMapper mapper,Path temporary,int pageSize,
        FileWorkGate gate) {
        this.initialization=initialization;this.runs=runs;this.inventory=inventory;this.mappings=mappings;this.scanner=scanner;
        this.reader=reader;this.publisher=publisher;this.safety=safety;this.objects=objects;this.storage=storage;this.mapper=mapper;
        if(pageSize<1 || pageSize>500) throw new IllegalArgumentException("Invalid intake page size");
        this.temporary=temporary;this.pageSize=pageSize;this.gate=Objects.requireNonNull(gate);
    }

    void configureSourceRefresh(boolean enabled){this.sourceRefreshEnabled=enabled;}


    public boolean runOne(String worker) {
        FileWorkGate.Work work;
        try {work=gate.open(FileWorkGate.Kind.NAS_SCAN);}
        catch(BusinessException unavailable) {
            if("PLATFORM_FILE_MAINTENANCE".equals(unavailable.getCode())) return false;
            throw unavailable;
        }
        try(work) {return runAdmitted(worker);}
    }

    private boolean runAdmitted(String worker) {
        for(var candidate:runs.claimable()) {
            NasInitializationLease lease;
            try(var claimWork=gate.open(FileWorkGate.Kind.NAS_SCAN)) {
                lease=initialization.claim(candidate.actor(),candidate.projectHandle(),candidate.runHandle(),candidate.rowVersion(),worker,120);
            }
            catch(BusinessException unavailable) {continue;}
            process(lease);
            return true;
        }
        return false;
    }

    private void process(NasInitializationLease initial) {
        var current=new java.util.concurrent.atomic.AtomicReference<>(initial);
        try {
            var context=withLease(initial,(root,run)->new Context(root,run.phase(),mappings.requireById(root.mappingId())));
            long epoch=inventory.epoch(initial.runHandle());
            AdmittedRoot admitted=source(()->scanner.admitWorkerRoot(Path.of(context.mapping.nasPath()),context.root.identity(),
                initial.runHandle()+":"+context.root.latestGeneration()+":"+epoch));
            switch(context.phase) {
                case DISCOVER,INVENTORY -> {
                    var state=withLease(initial,(root,run)->inventory.loadOrCreate(initial,admitted,reader));
                    if(state.checkpoint().pass()==ResumableNasInventoryReader.Pass.COMPLETE) {
                        current.set(advance(initial,NasInitializationPhase.STABILIZE));
                    } else {
                        var page=source(()->reader.next(admitted,state.checkpoint(),pageSize,Thread.currentThread()::isInterrupted));
                        if(page.status()==ResumableNasInventoryReader.Status.INCOMPLETE) {
                            if(page.failure()==com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Failure.DIRECTORY_CHANGED) {
                                var nextRoot=new AdmittedRoot(initial.runHandle()+":"+context.root.latestGeneration()+":"+(epoch+1),
                                    admitted.authority(),admitted.root(),admitted.authorityIdentity(),admitted.rootIdentity(),admitted.storeName(),admitted.storeType());
                                current.set(withLease(initial,(root,run)->inventory.restart(root,initial,state,nextRoot,reader)));
                            } else throw NasInitializationRepository.conflict("NAS_INTAKE_"+page.failure().name());
                        } else current.set(withLease(initial,(root,run)->inventory.commitPage(root,initial,state,page)));
                    }
                }
                case STABILIZE -> current.set(advance(initial,NasInitializationPhase.RECONCILE));
                case RECONCILE -> {
                    var entries=inventory.work(initial.runHandle(),"PENDING",50);
                    if(entries.isEmpty()) current.set(advance(initial,NasInitializationPhase.OBJECTIFY));
                    else withLease(initial,(root,run)-> {
                        for(var entry:entries) inventory.registered(entry,publisher.register(root.projectId(),initial.actorId(),context.mapping,entry));
                        return null;
                    });
                }
                case OBJECTIFY -> {
                    var entries=inventory.work(initial.runHandle(),"REGISTERED",1);
                    if(entries.isEmpty()) entries=inventory.work(initial.runHandle(),"WAITING",1);
                    if(entries.isEmpty()) {
                        if(inventory.pendingRetry(initial.runHandle())) withLease(initial,(root,run)->{inventory.waitForRetry(initial.runHandle());return null;});
                        else if(inventory.terminalFailure(initial.runHandle())) throw NasInitializationRepository.conflict("NAS_INTAKE_FILE_RETRIES_EXHAUSTED");
                        else current.set(advance(initial,NasInitializationPhase.VERIFY));
                    }
                    else {
                        var entry=entries.getFirst();
                        try(var heartbeat=heartbeat(initial)) {
                            var prepared=source(()->objects.prepareProjectIntakeMirror(initial.actorId(),context.root.projectId(),entry.fileId(),
                                safety.prepareForIntake(context.root.projectId(),entry.fileId(),admitted,
                                    new ResumableNasInventoryReader.Entry(entry.relativePath(),com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Kind.FILE,
                                        entry.sizeBytes(),entry.modifiedAt(),entry.identity(),null))));
                            heartbeat.requireLive();
                            current.set(withLease(initial,(root,run)-> {
                                scanner.admitWorkerRoot(Path.of(context.mapping.nasPath()),root.identity(),admitted.admissionId());
                                objects.publishProjectIntakeMirror(prepared);
                                inventory.verified(entry);
                                publisher.published(root.projectId(),initial.actorId(),entry);
                                return runs.checkpoint(root,initial,NasInitializationPhase.OBJECTIFY,publishedProgress(run.progress(),entry.sizeBytes()),"");
                            }));
                        } catch(BusinessException fileFailure) {
                            String code=fileFailure.getCode();
                            if(sourceRefreshEnabled && Set.of("STORAGE_CONTENT_SOURCE_CHANGED","STORAGE_CONTENT_SOURCE_NOT_READY",
                                "STORAGE_SOURCE_NOT_STABLE").contains(code)) {
                                try {
                                    current.set(withLease(initial,(root,run)->inventory.restartChangedSource(root,initial,entry,admitted,reader)));
                                    break;
                                } catch(BusinessException refreshFailure) {
                                    if(!"NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING".equals(refreshFailure.getCode()))throw refreshFailure;
                                    code=refreshFailure.getCode();
                                }
                            }
                            String recordedCode=code;
                            var decision=NasIntakeFailurePolicy.decide(recordedCode,entry.failures());
                            if(decision.projectBlocked() || "NAS_INITIALIZATION_LEASE_LOST".equals(recordedCode)) throw fileFailure;
                            current.set(withLease(initial,(root,run)->{
                                inventory.fileFailure(entry,recordedCode,decision);
                                var before=run.progress();
                                var progress=new com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress(before.observed(),before.eligible(),
                                    before.objectified(),before.verified(),before.excluded(),before.waiting(),
                                    before.problem()+("FAILED".equals(decision.state())?1:0),before.observedBytes(),before.verifiedBytes(),
                                    before.inventoryComplete(),before.totalFiles(),before.totalBytes(),before.transferredBytes());
                                return runs.checkpoint(root,initial,NasInitializationPhase.OBJECTIFY,progress,"");
                            }));
                        }
                    }
                }
                case VERIFY -> {
                    withLease(initial,(root,run)->{inventory.verifyCanonical(initial.runHandle(),root.projectId());return null;});
                    var manifest=manifest(initial,context.root.projectId(),context.root.latestGeneration());
                    withLease(initial,(root,run)-> {
                        scanner.admitWorkerRoot(Path.of(context.mapping.nasPath()),root.identity(),admitted.admissionId());
                        inventory.verifyCanonical(initial.runHandle(),root.projectId());
                        inventory.saveManifest(initial.runHandle(),manifest);
                        runs.finish(root,initial,manifest.checksum());
                        return null;
                    });
                    return;
                }
                default -> throw NasInitializationRepository.conflict("NAS_INTAKE_PHASE_INVALID");
            }
            var lease=current.get();
            withLease(lease,(root,run)->{runs.yield(lease);return null;});
        } catch(Exception failure) {
            var lease=current.get();
            String code=failure instanceof BusinessException business?business.getCode():"NAS_INTAKE_PROCESSING_FAILED";
            LOG.warn("NAS intake quantum stopped run={} code={}",lease.runHandle(),code);
            boolean temporary=Set.of("NAS_INITIALIZATION_SOURCE_BUSY","NAS_INITIALIZATION_SOURCE_TIMEOUT","NAS_INITIALIZATION_SOURCE_UNAVAILABLE",
                "NAS_INTAKE_SOURCE_UNAVAILABLE").contains(code);
            try {withLease(lease,(root,run)->{
                inventory.failure(lease.runHandle(),code,temporary);
                if(temporary){runs.delay(lease,30);runs.yield(lease);}else runs.fail(lease);
                return null;
            });}
            catch(BusinessException fenced) { /* Pause, cancel, revocation or expiry wins; never mutate a newer owner. */ }
        }
    }

    private NasInitializationLease advance(NasInitializationLease lease,NasInitializationPhase phase) {
        return withLease(lease,(root,run)->runs.checkpoint(root,lease,phase,run.progress(),""));
    }

    private static com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress publishedProgress(
        com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress before,long bytes) {
        return new com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress(before.observed(),before.eligible(),
            Math.addExact(before.objectified(),1),Math.addExact(before.verified(),1),before.excluded(),before.waiting(),before.problem(),
            before.observedBytes(),Math.addExact(before.verifiedBytes(),bytes),before.inventoryComplete(),before.totalFiles(),before.totalBytes(),null);
    }

    private StorageService.NasDirectoryManifest manifest(NasInitializationLease lease,long project,long generation) throws Exception {
        Files.createDirectories(temporary);
        Path file=Files.createTempFile(temporary,"nas-manifest-",".jsonl");
        try(var heartbeat=heartbeat(lease)) {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            long size=0;
            try(var output=new java.security.DigestOutputStream(Files.newOutputStream(file),digest)) {
                byte[] header=(mapper.writeValueAsString(Map.of("format","nas-directory-manifest-v1","generation",generation))+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                output.write(header);size=header.length;
                long after=0;
                while(true) {
                    var page=inventory.manifestPage(lease.runHandle(),after,500);
                    if(page.isEmpty()) break;
                    for(var entry:page) {
                        byte[] line=(mapper.writeValueAsString(entry)+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        size=Math.addExact(size,line.length);
                        if(size>128L*1024*1024) throw NasInitializationRepository.conflict("NAS_INTAKE_MANIFEST_LIMIT");
                        output.write(line);after=((Number)entry.get("sequence")).longValue();
                    }
                    heartbeat.requireLive();
                }
            }
            heartbeat.requireLive();
            return storage.storeNasDirectoryManifest(project,lease.runHandle(),generation,file,size,HexFormat.of().formatHex(digest.digest()));
        } finally {Files.deleteIfExists(file);}
    }

    private NasIntakeLeaseHeartbeat heartbeat(NasInitializationLease lease) {
        return new NasIntakeLeaseHeartbeat(gate,HEARTBEATS,
            ()->withLease(lease,(root,run)->{runs.renew(lease);return null;}),java.time.Duration.ofSeconds(20));
    }

    private <T> T withLease(NasInitializationLease lease,
        java.util.function.BiFunction<NasInitializationRepository.Root,NasInitializationRun,T> action) {
        try(var work=gate.open(FileWorkGate.Kind.NAS_SCAN)) {return initialization.withLease(lease,action);}
    }

    private <T> T source(Callable<T> action) throws Exception {
        try(var work=gate.open(FileWorkGate.Kind.SOURCE_IO)) {return action.call();}
    }
    private static ScheduledThreadPoolExecutor heartbeats() {
        var timer=new ScheduledThreadPoolExecutor(2,r->{var thread=new Thread(r,"nas-intake-heartbeat");thread.setDaemon(true);return thread;});
        timer.setRemoveOnCancelPolicy(true);return timer;
    }
    private record Context(NasInitializationRepository.Root root,NasInitializationPhase phase,PathMappingResponse mapping) {}
}
