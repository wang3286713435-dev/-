package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import java.nio.file.Path;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Uses the same canonical directories, source bindings and file identities as DataHub/Collab. */
@Service
public class NasIntakeCanonicalPublisher {
    private final BimAssetRepository files;
    private final DynamicNasSourceBindingService bindings;
    private final LogicalDirectoryRepository directories;
    private final ProjectChangeRepository events;
    private final NasCompletedInventoryReconciler reconciliation;
    public NasIntakeCanonicalPublisher(BimAssetRepository files,DynamicNasSourceBindingService bindings,
                                      LogicalDirectoryRepository directories,ProjectChangeRepository events) {
        this(files,bindings,directories,events,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public NasIntakeCanonicalPublisher(BimAssetRepository files,DynamicNasSourceBindingService bindings,
        LogicalDirectoryRepository directories,ProjectChangeRepository events,NasCompletedInventoryReconciler reconciliation) {
        this.files=files;this.bindings=bindings;this.directories=directories;this.events=events;this.reconciliation=reconciliation;
    }
    NasCompletedInventoryReconciler.MissingPage observeMissing(long project,long actor,PathMappingResponse mapping,
        String run,long epoch,long after) {
        if(reconciliation==null)throw NasInitializationRepository.conflict("NAS_SYNCHRONIZATION_NOT_CONFIGURED");
        return reconciliation.observeMissing(project,actor,mapping,run,epoch,after);
    }
    Long register(long project,long actor,PathMappingResponse mapping,NasIntakeInventoryRepository.WorkEntry entry) {
        if(!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Long.valueOf(project).equals(mapping.projectId()) || !"NAS".equals(mapping.providerCode()))
            throw NasInitializationRepository.conflict("NAS_INTAKE_TRANSACTION_REQUIRED");
        String relative=entry.relativePath();
        Path path=Path.of(relative);
        if(path.isAbsolute() || !path.normalize().equals(path) || path.startsWith("..") || relative.isBlank() || relative.indexOf('\\')>=0)
            throw NasInitializationRepository.conflict("NAS_INTAKE_ENTRY_INVALID");
        int slash=relative.lastIndexOf('/');
        String parent=slash<0?"":relative.substring(0,slash), name=slash<0?relative:relative.substring(slash+1);
        var parentDirectory=directories.findActiveIntakePath(project,parent)
            .orElseThrow(()->NasInitializationRepository.conflict("NAS_INTAKE_PARENT_NOT_READY"));
        String eventKey="nas-intake:"+entry.runHandle()+":"+entry.scanEpoch()+":"+entry.pathDigest();
        if("DIRECTORY".equals(entry.kind())) {
            long directory=directories.findActiveIntakePath(project,relative).map(LogicalDirectoryRepository.LogicalDirectoryRecord::id)
                .orElseGet(()->directories.insertDirectory(project,parentDirectory.id(),relative,name,parent,0,"LEGACY_NAS",false,actor));
            events.appendCommandEvent(project,"DIRECTORY_CHANGED","DIRECTORY",Long.toString(directory),"nas.intake.directory",actor,eventKey);
            return null;
        }
        if(!"FILE".equals(entry.kind())) throw NasInitializationRepository.conflict("NAS_INTAKE_ENTRY_INVALID");
        if(reconciliation!=null)reconciliation.relocateIfProven(project,actor,mapping,entry);
        Path source=Path.of(mapping.nasPath()).resolve(path);
        var observation=bindings.bindInventory(mapping,source,entry.sizeBytes(),entry.modifiedAt().toEpochMilli(),entry.identity(),()-> {
            long file=files.findFileIdByStorageUri(project,"nas://"+source).orElseGet(()->{
                long created=files.insertFileAsset(project,name,model(name)?"MODEL":"OTHER",entry.sizeBytes(),"nas://"+source,"NAS",source.toString(),
                    NasInitializationApplicationService.digest(source.toString()),null,"V1","NAS","VERIFIED_INVENTORY",actor);
                files.markNasInventoryDraft(project,created,actor);
                return created;
            });
            var record=files.getFileByIdPlain(file).orElseThrow(()->NasInitializationRepository.conflict("NAS_INTAKE_FILE_CHANGED"));
            return new DynamicNasSourceBindingService.InventoryFile(file,record.assetUuid());
        },actor);
        files.bindNasInventoryDirectory(project,observation.fileId(),parentDirectory.id(),relative,actor);
        events.appendCommandEvent(project,"FILE_CHANGED","FILE",observation.assetUuid(),"nas.intake.register",actor,eventKey);
        return observation.fileId();
    }
    int retireMissingDirectories(long project,long actor,PathMappingResponse mapping,String run,long epoch) {
        if(reconciliation==null)throw NasInitializationRepository.conflict("NAS_INTAKE_RECONCILER_NOT_CONFIGURED");
        return reconciliation.retireMissingDirectories(project,actor,mapping,run,epoch);
    }
    private static boolean model(String name) {
        String lower=name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".ifc") || lower.endsWith(".rvt") || lower.endsWith(".nwd") || lower.endsWith(".nwc");
    }

    void published(long project,long actor,NasIntakeInventoryRepository.WorkEntry entry) {
        var file=files.getFileByIdPlain(entry.fileId()).orElseThrow(()->NasInitializationRepository.conflict("NAS_INTAKE_FILE_CHANGED"));
        events.appendCommandEvent(project,"FILE_CHANGED","FILE",file.assetUuid(),"nas.intake.published",actor,
            "nas-intake:"+entry.runHandle()+":"+entry.scanEpoch()+":"+entry.pathDigest()+":published");
    }
}
