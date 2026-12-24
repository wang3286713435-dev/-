package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptContextRepositoryAdapter;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimSourceMaterializerExecutionAdapter;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2CandidatePublicationOrchestrator;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2OperationIdentityFactory;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacPendingWorkRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2LocalAttemptCleanupRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwLiveProgressTracker;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "delivery.bim-lw.mac-worker", name = "enabled", havingValue = "true")
class BimLwMacWorkerConfiguration {
    private static final String WORKER = "delivery.bim-lw.mac-worker.";
    private static final String ROUTE = "delivery.bim-lw.mac-manual-route.";
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BimLwMacWorkerConfiguration.class);

    record LocalSite(BimLwMacInstalledSite installed) { }

    @Bean
    LocalSite bimLwMacInstalledSite(Environment env, NamedParameterJdbcTemplate jdbc, BimLwMacManualRoute route) {
        rejectCompetingWorkers(env);
        try {
            boolean autoBindSocket = env.getProperty(WORKER + "auto-bind-runtime-socket", Boolean.class, true);
            var installed = BimLwMacInstalledSite.load(Path.of(env.getRequiredProperty(WORKER + "site-properties")),
                env.getRequiredProperty(WORKER + "site-sha256"), jdbc, Clock.systemUTC(), autoBindSocket);
            var target = installed.target();
            if (!env.getRequiredProperty(ROUTE + "worker-build-id").equals(target.workerBuildId())
                || !env.getRequiredProperty(ROUTE + "converter-version").equals(target.converterVersion())
                || !env.getRequiredProperty(ROUTE + "config-digest").equals(target.configDigest())) {
                throw new IllegalStateException("Mac route target does not match the installed converter");
            }
            route.setLocalHostAvailability(installed::available);
            route.setLocalHostAdmission(installed::admitted);
            return new LocalSite(installed);
        } catch (java.io.UncheckedIOException | IllegalArgumentException | IllegalStateException unavailable) {
            LOG.error("BIM_LW_MAC_HOST_IDENTITY_UNVERIFIED: conversion paused; platform APIs remain online ({})",
                unavailable.getClass().getSimpleName());
            return new LocalSite(null);
        }
    }

    @Bean
    BimLwMacExplicitRetry bimLwMacExplicitRetry(Environment env, NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager tx, LocalSite installation, BimLwMacManualRoute route,
        com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort admission) {
        var site = installation.installed();
        if (site == null) return null;
        boolean pool = env.getProperty(ROUTE + "audited-project-pool", Boolean.class, false);
        long project = pool ? 0L : env.getRequiredProperty(WORKER + "project-id", Long.class);
        return new BimLwMacExplicitRetry(id -> pool ? route.assignedTo(id) : id == project, route, site.slots(tx),
            admission, authority -> new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RetryRepository(jdbc, tx, authority));
    }

    @Bean(destroyMethod = "close")
    BimLwMacWorkerScheduler.LeaseScheduler bimLwMacLeaseScheduler() {
        return new BimLwMacWorkerScheduler.LeaseScheduler();
    }

    @Bean(destroyMethod = "close")
    BimLwMacWorkerScheduler bimLwMacWorkerScheduler(Environment env, NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager tx, BimLwMacManualRoute route, BimLwV2PublicationRepository publication,
        BimLwV2AttemptLifecycleRepository lifecycle, BimLwV2AttemptContextRepository context,
        BimLwV2PublicationPreparationRepository preparation, ArtifactStorePort artifacts,
        ObjectificationReadPort sourceReads, ObjectProvider<ExactSourceGrantIssuer> grantIssuer,
        @Qualifier("bimLwMacLeaseScheduler") BimLwMacWorkerScheduler.LeaseScheduler heartbeat,
        ObjectProvider<HealthEndpoint> health, LocalSite installation,
        ObjectProvider<BimLwLiveProgressTracker> progressTrackerProvider) {
        var site = installation.installed();
        if (site == null) return null;
        var progressTracker = progressTrackerProvider.getIfAvailable();
        var sourceGrants = grantIssuer.getObject();
        boolean pool = env.getProperty(ROUTE + "audited-project-pool", Boolean.class, false);
        var scope = new BimLwMacPendingWorkRepository.Scope(pool ? 0L : env.getRequiredProperty(WORKER + "project-id", Long.class),
            env.getRequiredProperty(ROUTE + "cohort-key"), env.getRequiredProperty(ROUTE + "cohort-version", Long.class),
            env.getRequiredProperty(ROUTE + "worker-build-id"), env.getRequiredProperty(ROUTE + "converter-version"),
            env.getRequiredProperty(ROUTE + "config-digest"),
            pool);
        var target = site.target();
        String leaseOwner = env.getRequiredProperty(ROUTE + "lease-owner");
        var cleanup = new BimLwV2LocalAttemptCleanupRepository(jdbc, tx,
            env.getRequiredProperty(ROUTE + "cleanup-node-id-hash"));
        var pending = new BimLwMacPendingWorkRepository(jdbc, route, scope);
        var contextPort = new BimLwV2AttemptContextRepositoryAdapter(context);
        var sources = new BimSourceMaterializerExecutionAdapter(new BimSourceMaterializer(sourceReads), sourceGrants::issue);
        var publisher = new BimLwV2CandidatePublicationOrchestrator(context, new BimLwV2AttemptTargetMapper(),
            new BimArtifactPackageReader(), new BimLwV2OperationIdentityFactory(), artifacts, preparation,
            new BimLwV2ManifestBinder(), new BimArtifactSemanticValidator(), new BimLwV2PublicationEvidenceGate(), publication);
        var slots = site.slots(tx);
        var consumer = new BimLwMacScopedConsumer(scope, target.providerVersion(), leaseOwner,
            env.getProperty(WORKER + "lease-seconds", Integer.class, 180), site.attemptsRoot(), pending::next,
            site.hostGate()::requireAdmission, (work, start, attempts) -> {
                long jobId = work.identity().jobId();
                if (progressTracker != null) {
                    progressTracker.recordJobFixed(jobId, "CLAIMED", 6, "已领取任务，准备从 NAS 拉取源模型…");
                }
                try (var ignoredScope = BimLwLiveProgressTracker.bindCurrentJob(jobId, progressTracker)) {
                    var coordinator = new BimLwMacSingleClaimCoordinator(publication, site.hostGate()::requireSameHost,
                        slots, (command, guard) -> new BimLwMacGuardedExecutionFactory(
                            contextPort, lifecycle.forExactMac(work.identity(), guard),
                            cleanup, sources, site.runtimeFactory(contextPort),
                            candidate -> {
                                if (progressTracker != null) {
                                    progressTracker.recordJobTimedStage(jobId, "VALIDATING", 59, 69, 25L, "正在校验轻量化产物并写入存储");
                                }
                                publisher.publishMac(new BimLwV2CandidatePublicationOrchestrator.Command(candidate.claim(),
                                    candidate.leaseOwner(), candidate.packageRoot(), candidate.fragmentsProbe(),
                                    candidate.ownershipProbe()::assertOwned), work.identity(), guard);
                                if (progressTracker != null) {
                                    progressTracker.recordJobFixed(jobId, "CONVERTED", 70, "本机轻量化已完成，准备上传 COS…");
                                }
                            }, heartbeat).execute(command, guard),
                        site.terminal()::requireTerminalAndClean);
                    coordinator.run(work.identity(), start, work.fence(), attempts);
                } catch (RuntimeException failure) {
                    if (progressTracker != null) {
                        progressTracker.clearJob(jobId);
                    }
                    throw failure;
                }
            });
        return new BimLwMacWorkerScheduler(() -> {
            var endpoint = health.getIfAvailable();
            boolean healthy = endpoint != null && Status.UP.equals(endpoint.health().getStatus());
            site.sample(healthy);
        }, consumer);
    }

    private static void rejectCompetingWorkers(Environment env) {
        for (String key : new String[] {"delivery.bim-lw.activation.worker", "delivery.bim-lw.activation.retry",
            "bim-lw.worker.enabled", "bim-lw.retry.enabled", "delivery.bim-lw.remote-gateway.enabled",
            "delivery.bim-lw.automation.discovery.enabled", "delivery.bim-lw.submission.enabled"}) {
            if (env.getProperty(key, Boolean.class, false)) {
                throw new IllegalStateException("BIM-LW Mac worker cannot run with competing worker paths");
            }
        }
    }
}
