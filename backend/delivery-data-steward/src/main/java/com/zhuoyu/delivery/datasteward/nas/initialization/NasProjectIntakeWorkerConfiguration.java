package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.application.NasAutoMountCoordinator;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.*;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name={"delivery.nas.initialization.enabled","delivery.nas.initialization.worker.enabled"},havingValue="true")
public class NasProjectIntakeWorkerConfiguration {
    @Bean NasProjectIntakeProcessor nasProjectIntakeProcessor(NasInitializationApplicationService initialization,
        NasInitializationRepository runs,NasIntakeInventoryRepository inventory,AssetPathMappingRepository mappings,
        NasProjectRootScanner scanner,NasIntakeCanonicalPublisher publisher,NasGenerationContentSafetyVerifier safety,
        com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataIntentRepository metadata,
        com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataBoundary metadataBoundary,
        StorageMigrationApplicationService objects,StorageService storage,ObjectMapper mapper,FileWorkGate gate,
        ObjectProvider<NasAutoMountCoordinator> autoMount,
        ObjectProvider<NasRemountRecovery> remountRecovery,
        @Value("${delivery.nas.initialization.inventory.helper:}") String helper,
        @Value("${delivery.nas.initialization.inventory.helper-sha256:}") String helperSha,
        @Value("${delivery.nas.initialization.inventory.python:}") String python,
        @Value("${delivery.nas.initialization.inventory.python-sha256:}") String pythonSha,
        @Value("${delivery.nas.initialization.inventory.timeout-ms:5000}") long timeout,
        @Value("${delivery.nas.initialization.worker.page-size:100}") int page,
        @Value("${delivery.nas.initialization.worker.source-refresh.enabled:false}") boolean sourceRefresh,
        @Value("${delivery.nas.initialization.sync.enabled:false}") boolean continuousSync,
        @Value("${delivery.nas.initialization.remount-continuity.enabled:false}") boolean remountContinuity,
        @Value("${delivery.nas.initialization.worker.temporary-directory:${java.io.tmpdir}/zhuoyu-nas-intake}") String temporary) {
        var port=new PythonPinnedDirectoryPort(mapper,Path.of(helper),helperSha,Path.of(python),pythonSha,Duration.ofMillis(timeout),gate);
        var processor=new NasProjectIntakeProcessor(initialization,runs,inventory,mappings,scanner,
            new ResumableNasInventoryReader(port,ResumableNasInventoryReader.Limits.defaults()),publisher,safety,objects,storage,mapper,Path.of(temporary),page,gate);
        processor.configureSourceRefresh(sourceRefresh);
        processor.configureMetadata(metadata,metadataBoundary);
        processor.configureContinuousSync(continuousSync);
        processor.configureAutoMount(autoMount.getIfAvailable());
        processor.configureRemountContinuity(remountRecovery.getIfAvailable(),remountContinuity);
        return processor;
    }
    @Bean
    @ConditionalOnProperty(name="delivery.nas.initialization.sync.enabled",havingValue="true")
    NasContinuousSyncScheduler nasContinuousSyncScheduler(NasInitializationRepository runs,
        NasInitializationApplicationService initialization,FileWorkGate gate,
        @Value("${delivery.nas.initialization.sync.cooldown-seconds:300}") int cooldown) {
        return new NasContinuousSyncScheduler(runs,initialization,gate,cooldown);
    }

    @Bean(destroyMethod="close") IntakePoller nasProjectIntakePoller(NasProjectIntakeProcessor processor,
        @Value("${delivery.nas.initialization.worker.concurrency:1}") int concurrency) {
        return new IntakePoller(processor, concurrency);
    }

    static final class IntakePoller implements AutoCloseable {
        private final NasProjectIntakeProcessor processor;
        private final int maxConcurrency;
        private final ThreadPoolExecutor pool;
        IntakePoller(NasProjectIntakeProcessor processor){this(processor,2);}
        IntakePoller(NasProjectIntakeProcessor processor,int concurrency){
            this.processor=processor;
            this.maxConcurrency=Math.max(1,Math.min(2,concurrency));
            this.pool=new ThreadPoolExecutor(0,this.maxConcurrency,30,TimeUnit.SECONDS,new SynchronousQueue<>(),r->{
                var thread=new Thread(r,"nas-project-intake");thread.setDaemon(true);return thread;
            },new ThreadPoolExecutor.AbortPolicy());
        }
        @Scheduled(fixedDelayString="${delivery.nas.initialization.worker.poll-ms:1000}")
        public void tick(){
            for(int slot=0;slot<maxConcurrency;slot++) try {pool.execute(()->processor.runOne("nas-intake-"+java.util.UUID.randomUUID()));}
            catch(RejectedExecutionException busy){break;}
        }
        public void close(){pool.shutdownNow();}
    }
}
