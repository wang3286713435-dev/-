package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecyclePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecycleRepositoryAdapter;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2CandidatePublicationOrchestrator;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2OperationIdentityFactory;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactStagingPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactUploadOperations;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerExactSourcePort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerOpaqueTokenDeriver;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerRequestReplayPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerSourceTransferService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.DurableBimWorkerArtifactUploadService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.ObjectificationBimWorkerExactSourceAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlPolicy;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.JdbcBimWorkerRemoteControlLedger;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteGatewayFacade;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.ServiceBackedBimWorkerRemoteGatewayFacade;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerAttemptAccessAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerPublicationCleanupStoreAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerPublicationDecisionStoreAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerRequestReplayAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerUploadLedgerRepository;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationDecisionStorePort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationFragmentsProbeFactory;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationOwnershipProbeFactory;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.PortableDockerBimWorkerPublicationFragmentsProbeFactory;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.RemoteVerifiedBimArtifactMaterializer;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.RemoteVerifiedBimArtifactPublicationHandoffAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.staging.FileSystemBimWorkerArtifactStagingAdapter;
import java.time.Clock;
import java.util.Arrays;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Production composition root for the mTLS-only remote BIM worker protocol. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = "delivery.bim-lw.remote-gateway.enabled",
    havingValue = "true"
)
@EnableConfigurationProperties(BimWorkerRemoteGatewayProperties.class)
public class BimWorkerRemoteGatewayConfiguration {

    @Bean
    BimWorkerRemoteGatewayTlsPreflight bimWorkerRemoteGatewayTlsPreflight(
        Environment environment
    ) {
        return new BimWorkerRemoteGatewayTlsPreflight(environment);
    }

    @Bean
    BimWorkerOpaqueTokenDeriver bimWorkerOpaqueTokenDeriver(
        BimWorkerRemoteGatewayProperties properties
    ) {
        byte[] key = properties.tokenHmacKey();
        try {
            return new BimWorkerOpaqueTokenDeriver(key);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    @Bean
    JdbcBimWorkerAttemptAccessAdapter bimWorkerAttemptAccess(
        NamedParameterJdbcTemplate jdbc,
        BimWorkerOpaqueTokenDeriver tokens,
        com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy temporaryPreview
    ) {
        return new JdbcBimWorkerAttemptAccessAdapter(jdbc, tokens, temporaryPreview);
    }

    @Bean
    BimWorkerRequestReplayPort bimWorkerRequestReplayGuard(
        NamedParameterJdbcTemplate jdbc,
        BimWorkerRemoteGatewayProperties properties
    ) {
        return new JdbcBimWorkerRequestReplayAdapter(
            jdbc,
            properties.validatedReplayRetention()
        );
    }

    @Bean
    BimWorkerExactSourcePort bimWorkerExactSource(
        ExactSourceGrantIssuer grantIssuer,
        ExactSourceGrantValidator grantValidator,
        ObjectificationReadPort sourceReads
    ) {
        return new ObjectificationBimWorkerExactSourceAdapter(
            grantIssuer,
            grantValidator,
            sourceReads
        );
    }

    @Bean
    BimWorkerSourceTransferService bimWorkerSourceTransferService(
        JdbcBimWorkerAttemptAccessAdapter attemptAccess,
        BimWorkerExactSourcePort exactSource,
        BimWorkerRequestReplayPort replayGuard,
        BimWorkerRemoteGatewayProperties properties
    ) {
        return new BimWorkerSourceTransferService(
            attemptAccess,
            exactSource,
            replayGuard,
            Clock.systemUTC(),
            properties.transferLimits()
        );
    }

    @Bean
    BimWorkerArtifactStagingPort bimWorkerArtifactStaging(
        BimWorkerRemoteGatewayProperties properties
    ) {
        return new FileSystemBimWorkerArtifactStagingAdapter(
            properties.trustedStagingRoot(),
            properties.getMaxPackageBytes()
        );
    }

    @Bean
    BimWorkerPublicationDecisionStorePort bimWorkerPublicationDecisionStore(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactions
    ) {
        return new JdbcBimWorkerPublicationDecisionStoreAdapter(
            jdbc,
            transactions
        );
    }

    @Bean
    BimLwV2AttemptLifecyclePort bimWorkerAttemptLifecyclePort(
        BimLwV2AttemptLifecycleRepository repository
    ) {
        return new BimLwV2AttemptLifecycleRepositoryAdapter(repository);
    }

    @Bean
    PortableDockerBimWorkerPublicationFragmentsProbeFactory
        bimWorkerPublicationFragmentsProbeFactory(
            BimWorkerRemoteGatewayProperties properties
        ) {
        return new PortableDockerBimWorkerPublicationFragmentsProbeFactory(
            properties.trustedPublicationRoot(),
            properties.validatedFragmentsProbeDockerExecutable(),
            properties.validatedFragmentsProbeImage(),
            properties.validatedFragmentsProbeTimeout()
        );
    }

    @Bean
    BimWorkerPublicationOwnershipProbeFactory
        bimWorkerPublicationOwnershipProbeFactory(
            BimLwV2AttemptContextRepository contextRepository
        ) {
        return attempt -> () -> contextRepository.assertStillOwned(
            new BimLwV2AttemptClaim(
                attempt.attemptId(),
                attempt.jobId(),
                attempt.binding().leaseEpoch(),
                attempt.fencingToken()
            )
        );
    }

    @Bean
    BimLwV2CandidatePublicationOrchestrator
        remoteBimWorkerCandidatePublicationOrchestrator(
            BimLwV2AttemptContextRepository contextRepository,
            ArtifactStorePort artifactStore,
            BimLwV2PublicationPreparationRepository preparationRepository,
            BimLwV2PublicationRepository publicationRepository
        ) {
        return new BimLwV2CandidatePublicationOrchestrator(
            contextRepository,
            new BimLwV2AttemptTargetMapper(),
            new BimArtifactPackageReader(),
            new BimLwV2OperationIdentityFactory(),
            artifactStore,
            preparationRepository,
            new BimLwV2ManifestBinder(),
            new BimArtifactSemanticValidator(),
            new BimLwV2PublicationEvidenceGate(),
            publicationRepository
        );
    }

    @Bean
    RemoteVerifiedBimArtifactPublicationHandoffAdapter
        bimWorkerPublicationHandoff(
            BimWorkerPublicationDecisionStorePort decisionStore,
            BimWorkerArtifactStagingPort staging,
            BimWorkerPublicationOwnershipProbeFactory ownershipFactory,
            BimWorkerPublicationFragmentsProbeFactory fragmentsProbeFactory,
            BimLwV2CandidatePublicationOrchestrator orchestrator,
            BimWorkerOpaqueTokenDeriver tokens,
            BimWorkerRemoteGatewayProperties properties
        ) {
        String publisherHandle = tokens.derive(
            "bimpublisher_",
            "publication-publisher",
            properties.publisherInstanceIdentity()
        );
        return new RemoteVerifiedBimArtifactPublicationHandoffAdapter(
            decisionStore,
            new RemoteVerifiedBimArtifactMaterializer(
                properties.trustedPublicationRoot(),
                staging
            ),
            ownershipFactory,
            fragmentsProbeFactory,
            orchestrator,
            Clock.systemUTC(),
            publisherHandle,
            properties.validatedPublicationReservationTtl()
        );
    }

    @Bean
    BimWorkerArtifactUploadOperations bimWorkerArtifactUploadOperations(
        JdbcBimWorkerAttemptAccessAdapter attemptAccess,
        BimWorkerArtifactStagingPort staging,
        RemoteVerifiedBimArtifactPublicationHandoffAdapter publication,
        BimWorkerRequestReplayPort replayGuard,
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactions,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerRemoteGatewayProperties properties
    ) {
        return new DurableBimWorkerArtifactUploadService(
            attemptAccess,
            staging,
            publication,
            replayGuard,
            new JdbcBimWorkerUploadLedgerRepository(jdbc, transactions),
            Clock.systemUTC(),
            properties.uploadLimits(),
            tokens
        );
    }

    @Bean
    BimWorkerPublicationCleanupService bimWorkerPublicationCleanupService(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactions,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerPublicationDecisionStorePort decisionStore,
        BimWorkerRemoteGatewayProperties properties
    ) {
        return new BimWorkerPublicationCleanupService(
            new JdbcBimWorkerPublicationCleanupStoreAdapter(
                jdbc,
                transactions,
                tokens,
                decisionStore
            ),
            Clock.systemUTC(),
            properties.validatedCleanupAuthorizationTtl()
        );
    }

    @Bean
    BimWorkerRemoteGatewayFacade bimWorkerRemoteGatewayFacade(
        BimWorkerSourceTransferService sourceTransfer,
        BimWorkerArtifactUploadOperations artifactUpload,
        BimWorkerPublicationCleanupService cleanup
    ) {
        return new ServiceBackedBimWorkerRemoteGatewayFacade(
            sourceTransfer,
            artifactUpload,
            cleanup
        );
    }

    @Bean
    BimWorkerRemoteControlPolicy bimWorkerRemoteControlPolicy(
        BimWorkerRemoteGatewayProperties properties
    ) {
        return properties.controlPolicy();
    }

    @Bean
    JdbcBimWorkerRemoteControlLedger bimWorkerRemoteControlLedger(
        NamedParameterJdbcTemplate jdbc,
        BimLwV2AttemptClaimPort claims,
        BimLwV2AttemptLifecyclePort lifecycle,
        JdbcBimWorkerAttemptAccessAdapter attemptAccess,
        BimWorkerRemoteControlPolicy policy,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerPublicationDecisionStorePort decisionStore
    ) {
        return new JdbcBimWorkerRemoteControlLedger(
            jdbc,
            claims,
            lifecycle,
            attemptAccess,
            policy,
            Clock.systemUTC(),
            tokens,
            decisionStore
        );
    }

    @Bean
    BimWorkerRemoteControlService bimWorkerRemoteControlService(
        JdbcBimWorkerRemoteControlLedger ledger
    ) {
        return new BimWorkerRemoteControlService(ledger, Clock.systemUTC());
    }
}
