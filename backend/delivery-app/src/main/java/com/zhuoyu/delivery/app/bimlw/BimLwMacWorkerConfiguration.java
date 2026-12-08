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

    @Bean
    BimLwMacInstalledSite bimLwMacInstalledSite(Environment env, NamedParameterJdbcTemplate jdbc) {
        return BimLwMacInstalledSite.load(Path.of(env.getRequiredProperty(WORKER + "site-properties")),
            env.getRequiredProperty(WORKER + "site-sha256"), jdbc, Clock.systemUTC());
    }

    @Bean
    BimLwMacExplicitRetry bimLwMacExplicitRetry(Environment env, NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager tx, BimLwMacInstalledSite site, BimLwMacManualRoute route,
        com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort admission) {
        return new BimLwMacExplicitRetry(env.getRequiredProperty(WORKER + "project-id", Long.class), route, site.slots(tx),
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
        ObjectificationReadPort sourceReads, ExactSourceGrantIssuer sourceGrants,
        @Qualifier("bimLwMacLeaseScheduler") BimLwMacWorkerScheduler.LeaseScheduler heartbeat,
        ObjectProvider<HealthEndpoint> health, BimLwMacInstalledSite site) {
        rejectCompetingWorkers(env);
        var scope = new BimLwMacPendingWorkRepository.Scope(env.getRequiredProperty(WORKER + "project-id", Long.class),
            env.getRequiredProperty(ROUTE + "cohort-key"), env.getRequiredProperty(ROUTE + "cohort-version", Long.class),
            env.getRequiredProperty(ROUTE + "worker-build-id"), env.getRequiredProperty(ROUTE + "converter-version"),
            env.getRequiredProperty(ROUTE + "config-digest"));
        var target = site.target();
        if (!scope.workerBuildId().equals(target.workerBuildId())
            || !scope.converterVersion().equals(target.converterVersion()) || !scope.configDigest().equals(target.configDigest())) {
            throw new IllegalStateException("BIM-LW Mac installed runtime does not match the project route");
        }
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
                var coordinator = new BimLwMacSingleClaimCoordinator(publication, site.hostGate()::requireSameHost,
                    slots, (command, guard) -> new BimLwMacGuardedExecutionFactory(
                        contextPort, lifecycle.forExactMac(work.identity(), guard),
                        cleanup, sources, site.runtimeFactory(contextPort),
                        candidate -> publisher.publishMac(new BimLwV2CandidatePublicationOrchestrator.Command(candidate.claim(),
                            candidate.leaseOwner(), candidate.packageRoot(), candidate.fragmentsProbe(),
                            candidate.ownershipProbe()::assertOwned), work.identity(), guard), heartbeat).execute(command, guard),
                    site.terminal()::requireTerminalAndClean);
                coordinator.run(work.identity(), start, work.fence(), attempts);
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
