package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptContextRepositoryAdapter;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptExecutionService;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecycleRepositoryAdapter;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2CandidatePublicationAdapter;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LeaseHeartbeat;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2WorkerLoop;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimSourceMaterializerExecutionAdapter;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2CandidatePublicationOrchestrator;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2OperationIdentityFactory;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2CompletedPublicationRecoveryService;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupService;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2LocalAttemptCleanupRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRecoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.RestrictedFragmentsProbeAdapter;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsCandidateContainerCommandBuilder;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeContainerCommandBuilder;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeHostRuntimeIdentity;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeProcessRunner;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeRuntime;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimLwContainerRuntimeKind;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimLwRestrictedContainerProcessRunner;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimLwRestrictedOrphanContainerRecovery;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimLwV2OpenIfcConfigIdentity;
import com.zhuoyu.delivery.visualization.bimlw.runtime.IfcOpenShellEvidenceContainerCommandBuilder;
import com.zhuoyu.delivery.visualization.bimlw.runtime.RestrictedBimLwV2IfcWorkerRuntimeAdapter;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    prefix = "delivery.bim-lw.activation",
    name = "worker",
    havingValue = "true",
    matchIfMissing = false
)
@EnableConfigurationProperties(BimLwV2WorkerProperties.class)
@Import({
    BimLwV2WorkerScheduler.class,
    BimLwV2CompletedPublicationRecoveryScheduler.class,
    BimLwV2LocalAttemptCleanupScheduler.class
})
public class BimLwV2WorkerConfiguration {

    private static final String ROOTLESS_PREFLIGHT_FAILURE =
        "BIM_LW_ROOTLESS_RUNTIME_PREFLIGHT_FAILED";
    private static final BimLwContainerRuntimeKind AUDITED_RUNTIME_KIND =
        BimLwContainerRuntimeKind.PODMAN_ROOTLESS;
    private static final Duration ORPHAN_CONTAINER_RECOVERY_TIMEOUT =
        Duration.ofMinutes(1);

    @FunctionalInterface
    interface RootlessRuntimePreflight {
        void verify(BimLwV2WorkerProperties properties);
    }

    @Bean
    @ConditionalOnMissingBean(RootlessRuntimePreflight.class)
    RootlessRuntimePreflight bimLwV2RootlessRuntimePreflight() {
        return BimLwV2WorkerConfiguration::verifyRootlessRuntime;
    }

    @Bean(destroyMethod = "close")
    IsolatedHeartbeatScheduler bimLwV2HeartbeatScheduler() {
        return new IsolatedHeartbeatScheduler();
    }

    @Bean
    BimLwV2RecoveryIdentityGenerator bimLwV2RecoveryIdentityGenerator() {
        return new BimLwV2RecoveryIdentityGenerator();
    }

    @Bean
    BimLwV2PublicationRecoveryCandidates bimLwV2PublicationRecoveryCandidates(
        NamedParameterJdbcTemplate jdbcTemplate
    ) {
        return new BimLwV2PublicationRecoveryCandidates(jdbcTemplate);
    }

    @Bean
    BimLwV2CompletedPublicationRecoveryService bimLwV2PublicationRecoveryService(
        BimLwV2PublicationRecoveryRepository recoveryRepository,
        ArtifactStorePort artifactStore,
        BimLwV2PublicationRepository publicationRepository,
        BimLwV2AttemptLifecycleRepository lifecycleRepository,
        BimLwV2RecoveryIdentityGenerator identities
    ) {
        return new BimLwV2CompletedPublicationRecoveryService(
            recoveryRepository,
            artifactStore,
            new BimLwV2OperationIdentityFactory(),
            publicationRepository,
            lifecycleRepository,
            identities::nextFencingToken
        );
    }

    @Bean
    @ConditionalOnMissingBean(BimLwV2LocalAttemptCleanupRepository.class)
    BimLwV2LocalAttemptCleanupRepository bimLwV2LocalAttemptCleanupRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        BimLwV2WorkerProperties properties
    ) {
        return createLocalAttemptCleanupRepository(
            jdbcTemplate,
            transactionManager,
            properties,
            BimLwV2WorkerProperties.systemNodeIdentityFileAccess()
        );
    }

    static BimLwV2LocalAttemptCleanupRepository
        createLocalAttemptCleanupRepository(
            NamedParameterJdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            BimLwV2WorkerProperties properties,
            BimLwV2WorkerProperties.NodeIdentityFileAccess identityAccess
        ) {
        return new BimLwV2LocalAttemptCleanupRepository(
            jdbcTemplate,
            transactionManager,
            properties.localCleanupNodeIdHash(identityAccess)
        );
    }

    @Bean
    BimFragmentsProbeHostRuntimeIdentity bimLwV2HostRuntimeIdentity(
        BimLwV2WorkerProperties properties
    ) {
        return new BimFragmentsProbeHostRuntimeIdentity(
            properties.getHostUid(),
            properties.getHostGid(),
            properties.homeRoot(),
            properties.xdgRoot()
        );
    }

    @Bean
    BimLwRestrictedOrphanContainerRecovery
        bimLwV2OrphanContainerRecovery(
            BimLwV2WorkerProperties properties,
            BimFragmentsProbeHostRuntimeIdentity hostIdentity
        ) {
        return new BimLwRestrictedOrphanContainerRecovery(
            properties.getRuntimeExecutable(),
            AUDITED_RUNTIME_KIND,
            hostIdentity,
            ORPHAN_CONTAINER_RECOVERY_TIMEOUT
        );
    }

    @Bean
    BimLwV2LocalAttemptCleanupService bimLwV2LocalAttemptCleanupService(
        BimLwV2WorkerProperties properties,
        BimLwV2LocalAttemptCleanupRepository cleanupRepository,
        BimLwRestrictedOrphanContainerRecovery containerRecovery
    ) {
        return new BimLwV2LocalAttemptCleanupService(
            cleanupRepository,
            properties.attemptsRoot(),
            properties.getHostUid(),
            containerRecovery
        );
    }

    @Bean
    BimLwV2CompletedPublicationRecoveryLoop bimLwV2PublicationRecoveryLoop(
        BimLwV2WorkerProperties properties,
        BimLwV2PublicationRecoveryCandidates candidates,
        BimLwV2CompletedPublicationRecoveryService recoveryService,
        BimLwV2RecoveryIdentityGenerator identities
    ) {
        return new BimLwV2CompletedPublicationRecoveryLoop(
            candidates,
            command -> recoveryService.recover(command),
            identities::nextLeaseOwner,
            properties.getMaxJobs(),
            properties.getLeaseDuration().toSeconds()
        );
    }

    @Bean
    BimLwV2WorkerLoop bimLwV2WorkerLoop(
        BimLwV2WorkerProperties properties,
        BimLwV2AttemptClaimPort claimPort,
        BimLwV2AttemptContextRepository contextRepository,
        BimLwV2AttemptLifecycleRepository lifecycleRepository,
        BimLwV2LocalAttemptCleanupRepository localCleanupRepository,
        ObjectificationReadPort sourceReadPort,
        ArtifactStorePort artifactStore,
        BimLwV2PublicationPreparationRepository preparationRepository,
        BimLwV2PublicationRepository publicationRepository,
        BimLwV2LeaseHeartbeat.FixedDelayScheduler heartbeatScheduler,
        RootlessRuntimePreflight rootlessRuntimePreflight,
        ExactSourceGrantIssuer grantIssuer,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity
    ) {
        rootlessRuntimePreflight.verify(properties);
        IfcOpenShellEvidenceContainerCommandBuilder evidenceBuilder =
            new IfcOpenShellEvidenceContainerCommandBuilder(
                properties.getRuntimeExecutable(),
                AUDITED_RUNTIME_KIND,
                properties.getIfcImage(),
                properties.getIfcWorkerBuildId(),
                hostIdentity
            );
        BimFragmentsCandidateContainerCommandBuilder candidateBuilder =
            new BimFragmentsCandidateContainerCommandBuilder(
                properties.getRuntimeExecutable(),
                AUDITED_RUNTIME_KIND,
                properties.getFragmentsImage(),
                properties.getFragmentsWorkerBuildId(),
                hostIdentity
            );
        RestrictedFragmentsProbeAdapter fragmentsProbe =
            new RestrictedFragmentsProbeAdapter(
                new BimFragmentsProbeRuntime(
                    new BimFragmentsProbeContainerCommandBuilder(
                        properties.getRuntimeExecutable(),
                        properties.getFragmentsImage(),
                        hostIdentity
                    ),
                    new BimFragmentsProbeProcessRunner(
                        hostIdentity,
                        properties.getProbeRuntimeTimeout()
                    ),
                    new BimFragmentsProbeResultParser()
                ),
                properties.probeRoot()
            );
        BimArtifactSemanticValidator semanticValidator =
            new BimArtifactSemanticValidator();
        RestrictedBimLwV2IfcWorkerRuntimeAdapter runtime =
            new RestrictedBimLwV2IfcWorkerRuntimeAdapter(
                evidenceBuilder,
                candidateBuilder,
                new BimLwRestrictedContainerProcessRunner(
                    hostIdentity,
                    properties.getRuntimeTimeout()
                ),
                fragmentsProbe
            );
        BimLwV2AttemptLifecycleRepositoryAdapter lifecycle =
            new BimLwV2AttemptLifecycleRepositoryAdapter(
                lifecycleRepository
            );
        BimLwV2CandidatePublicationOrchestrator orchestrator =
            new BimLwV2CandidatePublicationOrchestrator(
                contextRepository,
                new BimLwV2AttemptTargetMapper(),
                new BimArtifactPackageReader(),
                new BimLwV2OperationIdentityFactory(),
                artifactStore,
                preparationRepository,
                new BimLwV2ManifestBinder(),
                semanticValidator,
                new BimLwV2PublicationEvidenceGate(),
                publicationRepository
            );
        BimLwV2AttemptExecutionService executions =
            new BimLwV2AttemptExecutionService(
                new BimLwV2AttemptContextRepositoryAdapter(
                    contextRepository
                ),
                lifecycle,
                localCleanupRepository,
                new BimSourceMaterializerExecutionAdapter(
                    new BimSourceMaterializer(sourceReadPort),
                    grantIssuer::issue
                ),
                runtime,
                new BimLwV2CandidatePublicationAdapter(orchestrator),
                BimLwV2LeaseHeartbeat.factory(
                    lifecycle,
                    heartbeatScheduler
                )
            );
        int leaseSeconds = Math.toIntExact(
            properties.getLeaseDuration().toSeconds()
        );
        BimLwV2AttemptClaimPort.ClaimRequest request =
            new BimLwV2AttemptClaimPort.ClaimRequest(
                properties.getMaxJobs(),
                "IFC_OPEN_SOURCE",
                candidateBuilder.workerBuildId(),
                candidateBuilder.converterVersion(),
                evidenceBuilder.imageDigest(),
                BimLwV2OpenIfcConfigIdentity.configHash(
                    evidenceBuilder.converterVersion(),
                    evidenceBuilder.workerBuildId(),
                    evidenceBuilder.imageDigest()
                ),
                "bim-lw-v2",
                leaseSeconds
            );
        return new BimLwV2WorkerLoop(
            lifecycleRepository,
            claimPort,
            executions,
            request,
            properties.attemptsRoot()
        );
    }

    static void verifyRootlessRuntime(BimLwV2WorkerProperties properties) {
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(
                properties.getRuntimeExecutable().toString(),
                "info",
                "--format={{.Host.Security.Rootless}}"
            );
            Map<String, String> environment = builder.environment();
            environment.clear();
            environment.put("HOME", properties.homeRoot().toString());
            environment.put(
                "XDG_RUNTIME_DIR",
                properties.xdgRoot().toString()
            );
            environment.put("LANG", "C");
            environment.put("LC_ALL", "C");
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = builder.start();
            if (!process.waitFor(15L, TimeUnit.SECONDS)) {
                terminate(process);
                throw rootlessPreflightFailure();
            }
            if (process.exitValue() != 0) {
                throw rootlessPreflightFailure();
            }
            byte[] output = process.getInputStream().readNBytes(16);
            if (process.getInputStream().read() != -1) {
                throw rootlessPreflightFailure();
            }
            String rootless = new String(
                output,
                StandardCharsets.US_ASCII
            ).trim();
            if (!"true".equals(rootless)) {
                throw rootlessPreflightFailure();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (process != null) terminate(process);
            throw rootlessPreflightFailure();
        } catch (IllegalStateException known) {
            throw known;
        } catch (Exception ignored) {
            if (process != null) terminate(process);
            throw rootlessPreflightFailure();
        }
    }

    private static void terminate(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static IllegalStateException rootlessPreflightFailure() {
        return new IllegalStateException(ROOTLESS_PREFLIGHT_FAILURE);
    }

    /**
     * Deliberately does not expose a {@code TaskScheduler} or
     * {@code ScheduledExecutorService} bean type. Spring's @Scheduled router
     * must never select the lease-heartbeat thread for long-running worker
     * ticks.
     */
    static final class IsolatedHeartbeatScheduler
        implements BimLwV2LeaseHeartbeat.FixedDelayScheduler, AutoCloseable {

        private final ScheduledThreadPoolExecutor executor;

        private IsolatedHeartbeatScheduler() {
            executor = new ScheduledThreadPoolExecutor(1, task -> {
                Thread thread = new Thread(task, "bim-lw-v2-heartbeat");
                thread.setDaemon(true);
                return thread;
            });
            executor.setRemoveOnCancelPolicy(true);
            executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        }

        @Override
        public BimLwV2LeaseHeartbeat.ScheduledTask scheduleWithFixedDelay(
            Runnable task,
            java.time.Duration initialDelay,
            java.time.Duration delay
        ) {
            ScheduledFuture<?> future = executor.scheduleWithFixedDelay(
                task,
                initialDelay.toNanos(),
                delay.toNanos(),
                TimeUnit.NANOSECONDS
            );
            return () -> future.cancel(false);
        }

        @Override
        public void close() {
            executor.shutdownNow();
        }
    }
}
