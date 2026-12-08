package com.zhuoyu.delivery.visualization.bimlw.application.publication;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactValidationException;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.ExactStagedV2PayloadReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactExpectedSource;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageVerificationException;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Executes the fail-closed CANARY-2 candidate-to-VISUAL_READY happy path.
 *
 * <p>This application service deliberately does not create jobs, acquire
 * attempts, recover unknown outcomes, or reconcile completed batches. It
 * consumes one already-owned attempt and rechecks its fence around every
 * filesystem, object-store, validation-probe, and publication boundary.</p>
 */
public final class BimLwV2CandidatePublicationOrchestrator {

    private static final String UNBOUND_V1_SCHEMA = "bim-lw-artifact-set/1";

    private final BimLwV2AttemptContextRepository contextRepository;
    private final BimLwV2AttemptTargetMapper targetMapper;
    private final BimArtifactPackageReader packageReader;
    private final BimLwV2OperationIdentityFactory identityFactory;
    private final ArtifactStorePort artifactStore;
    private final BimLwV2PublicationPreparationRepository
        preparationRepository;
    private final BimLwV2ManifestBinder manifestBinder;
    private final BimArtifactSemanticValidator semanticValidator;
    private final BimLwV2PublicationEvidenceGate evidenceGate;
    private final BimLwV2PublicationRepository publicationRepository;

    public BimLwV2CandidatePublicationOrchestrator(
        BimLwV2AttemptContextRepository contextRepository,
        BimLwV2AttemptTargetMapper targetMapper,
        BimArtifactPackageReader packageReader,
        BimLwV2OperationIdentityFactory identityFactory,
        ArtifactStorePort artifactStore,
        BimLwV2PublicationPreparationRepository preparationRepository,
        BimLwV2ManifestBinder manifestBinder,
        BimArtifactSemanticValidator semanticValidator,
        BimLwV2PublicationEvidenceGate evidenceGate,
        BimLwV2PublicationRepository publicationRepository
    ) {
        this.contextRepository = Objects.requireNonNull(
            contextRepository,
            "contextRepository"
        );
        this.targetMapper = Objects.requireNonNull(
            targetMapper,
            "targetMapper"
        );
        this.packageReader = Objects.requireNonNull(
            packageReader,
            "packageReader"
        );
        this.identityFactory = Objects.requireNonNull(
            identityFactory,
            "identityFactory"
        );
        this.artifactStore = Objects.requireNonNull(
            artifactStore,
            "artifactStore"
        );
        this.preparationRepository = Objects.requireNonNull(
            preparationRepository,
            "preparationRepository"
        );
        this.manifestBinder = Objects.requireNonNull(
            manifestBinder,
            "manifestBinder"
        );
        this.semanticValidator = Objects.requireNonNull(
            semanticValidator,
            "semanticValidator"
        );
        this.evidenceGate = Objects.requireNonNull(
            evidenceGate,
            "evidenceGate"
        );
        this.publicationRepository = Objects.requireNonNull(
            publicationRepository,
            "publicationRepository"
        );
    }

    public CandidatePublicationResult publish(Command command) {
        return publish(command, publicationRepository::publishVisualReady);
    }

    public CandidatePublicationResult publishMac(Command command, BimLwV2PublicationRepository.ExactPendingIdentity expected,
        BimLwV2AttemptOwnershipProbe hostSlot) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(hostSlot, "hostSlot");
        if (expected.jobId() != command.claim().jobId()) {
            throw new IllegalArgumentException("Mac publication does not match its claimed job");
        }
        // The SQL transaction checks the lease itself. Its host guard must not reenter JDBC.
        return publish(command, ready -> publicationRepository.publishExactMacReady(ready, expected, command.claim(), hostSlot));
    }

    private CandidatePublicationResult publish(Command command, ReadyPublisher readyPublisher) {
        Command safe = Objects.requireNonNull(command, "command");
        try {
            return publishBeforeOutcomeUncertainty(safe, readyPublisher);
        } catch (BimLwV2PublicationException classified) {
            throw classified;
        } catch (RuntimeException ownedFailure) {
            throw BimLwV2PublicationException.ownedFailure(ownedFailure);
        }
    }

    private CandidatePublicationResult publishBeforeOutcomeUncertainty(
        Command safe, ReadyPublisher readyPublisher
    ) {
        BimLwV2AttemptClaim claim = safe.claim();
        BimLwV2AttemptContext context = loadOwnedContext(claim);
        BimLwV2AttemptTargetMapper.MappedTargets targets = Objects.requireNonNull(
            targetMapper.map(context),
            "mapped targets"
        );

        assertOwned(safe);
        VerifiedBimArtifactPackage candidate;
        try {
            candidate = Objects.requireNonNull(
                packageReader.readAndVerify(
                    safe.packageRoot(),
                    new BimArtifactExpectedSource(
                        context.sourceChecksum(),
                        context.sourceSizeBytes()
                    )
                ),
                "verified candidate"
            );
        } catch (BimArtifactPackageVerificationException rejected) {
            if (isRetryablePackageFailure(rejected.code())) {
                throw BimLwV2PublicationException.ownedFailure(rejected);
            }
            throw BimLwV2PublicationException.finalOwnedFailure(rejected);
        }
        assertOwned(safe);

        requireCandidateTarget(targets, candidate);

        BimLwV2OperationIdentityFactory.OperationIdentity identity =
            Objects.requireNonNull(
                identityFactory.derive(context, targets, candidate),
                "operation identity"
            );

        assertOwned(safe);
        ArtifactStorePort.V2PayloadStageResult payloadStage =
            Objects.requireNonNull(
                artifactStore.storeVerifiedBimViewV2(
                    identity.batchHandle(),
                    identity.attemptHandle(),
                    identity.idempotencyKey(),
                    safe.packageRoot(),
                    candidate
                ),
                "payload stage"
            );
        requireStageIdentity(payloadStage, identity);
        assertOwned(safe);

        preparationRepository.beginValidation(
            new BimLwV2PublicationPreparationRepository.BeginValidationCommand(
                claim,
                safe.leaseOwner(),
                context.desiredTarget(),
                identity.batchHandle(),
                identity.attemptHandle(),
                identity.idempotencyKey()
            )
        );
        assertOwned(safe);

        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound;
        try {
            bound = Objects.requireNonNull(
                manifestBinder.bind(
                    targets.canonicalTarget(),
                    targets.desiredTarget(),
                    candidate,
                    payloadStage
                ),
                "bound manifest"
            );
        } catch (IllegalArgumentException rejected) {
            throw BimLwV2PublicationException.finalOwnedFailure(rejected);
        }
        BimArtifactSemanticValidator.ValidationResult semantic;
        try {
            semantic = Objects.requireNonNull(
                semanticValidator.validate(
                    bound.manifest(),
                    targets.expectedTarget(),
                    leaseCheckedPayloadReader(safe, payloadStage),
                    leaseCheckedFragmentsProbe(safe)
                ),
                "semantic evidence"
            );
        } catch (BimArtifactValidationException rejected) {
            BimLwV2PublicationException nested = findPublicationFailure(
                rejected
            );
            if (nested != null) {
                throw nested;
            }
            if (isRetryableSemanticFailure(rejected.failureCode())) {
                throw BimLwV2PublicationException.ownedFailure(rejected);
            }
            throw BimLwV2PublicationException.finalOwnedFailure(rejected);
        }
        BimLwV2PublicationEvidenceGate.ValidatedManifest validated;
        try {
            validated = Objects.requireNonNull(
                evidenceGate.accept(bound, semantic),
                "validated manifest"
            );
        } catch (IllegalArgumentException rejected) {
            throw BimLwV2PublicationException.finalOwnedFailure(rejected);
        }

        assertOwned(safe);
        ArtifactStorePort.V2ManifestSealCommand sealCommand =
            validated.sealCommand();
        requireSealIdentity(sealCommand, identity);
        ArtifactStorePort.V2BatchResult sealedResult = Objects.requireNonNull(
            artifactStore.sealVerifiedBimViewV2(sealCommand),
            "sealed batch result"
        );
        ArtifactStorePort.V2ArtifactBatch sealedBatch = requireBatchResult(
            sealedResult,
            identity,
            ArtifactStorePort.V2BatchState.STAGED,
            "sealed batch"
        );
        assertOwned(safe);

        BimLwV2PublicationPreparationRepository.PreparationResult prepared =
            Objects.requireNonNull(
                preparationRepository.prepareVisualPublication(
                    new BimLwV2PublicationPreparationRepository
                        .PrepareVisualPublicationCommand(
                            claim,
                            safe.leaseOwner(),
                            context.desiredTarget(),
                            validated,
                            sealedBatch
                        )
                ),
                "publication preparation"
            );
        if (prepared.artifactSetId() <= 0) {
            throw new IllegalStateException(
                "BIM-LW publication preparation returned an invalid artifact set"
            );
        }
        assertOwned(safe);

        return publishWithUncertainOutcome(
            safe,
            identity,
            prepared.artifactSetId(),
            readyPublisher
        );
    }

    private static void requireCandidateTarget(
        BimLwV2AttemptTargetMapper.MappedTargets targets,
        VerifiedBimArtifactPackage candidate
    ) {
        BimLwV2ManifestBinder.DesiredTarget desired = targets.desiredTarget();
        if (candidate.profile() != desired.profile()) {
            throw candidateRejected(
                "candidate profile does not match desired target"
            );
        }
        if (!UNBOUND_V1_SCHEMA.equals(candidate.manifestSchemaVersion())
            || !BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
                desired.manifestSchemaVersion()
            )) {
            throw candidateRejected(
                "candidate schema does not match desired target"
            );
        }
        VerifiedBimArtifactPackage.VerifiedConverter converter =
            candidate.converter();
        if (
            converter == null
                || !Objects.equals(converter.name(), desired.converterName())
                || !Objects.equals(
                    converter.version(),
                    desired.converterVersion()
                )
                || !Objects.equals(
                    converter.workerBuildId(),
                    desired.workerBuildId()
                )
        ) {
            throw candidateRejected(
                "candidate converter does not match desired target"
            );
        }
        if (
            candidate.config() == null
                || !Objects.equals(
                    candidate.config().hash(),
                    desired.configHash()
                )
        ) {
            throw candidateRejected(
                "candidate config does not match desired target"
            );
        }
    }

    private static BimLwV2PublicationException candidateRejected(
        String message
    ) {
        return BimLwV2PublicationException.finalOwnedFailure(
            new IllegalArgumentException(message)
        );
    }

    private static boolean isRetryableSemanticFailure(String failureCode) {
        return "BIM_LW_PAYLOAD_READ_FAILED".equals(failureCode)
            || "BIM_LW_SNAPSHOT_CLEANUP_FAILED".equals(failureCode)
            || "BIM_LW_FRAGMENTS_PROBE_FAILED".equals(failureCode);
    }

    private static boolean isRetryablePackageFailure(String failureCode) {
        return "BIM_ARTIFACT_PACKAGE_READ_FAILED".equals(failureCode)
            || "BIM_ARTIFACT_ROOT_INVALID".equals(failureCode);
    }

    private static BimLwV2PublicationException findPublicationFailure(
        Throwable failure
    ) {
        Throwable current = failure;
        while (current != null) {
            if (
                current instanceof BimLwV2PublicationException publication
                    && publication.ownershipLost()
            ) {
                return publication;
            }
            current = current.getCause();
        }
        return null;
    }

    private CandidatePublicationResult publishWithUncertainOutcome(
        Command command,
        BimLwV2OperationIdentityFactory.OperationIdentity identity,
        long artifactSetId,
        ReadyPublisher readyPublisher
    ) {
        BimLwV2AttemptClaim claim = command.claim();
        try {
            ArtifactStorePort.V2BatchResult publishedResult =
                Objects.requireNonNull(
                    artifactStore.publishV2(
                        new ArtifactStorePort.V2BatchCommand(
                            identity.batchHandle(),
                            identity.attemptHandle(),
                            identity.idempotencyKey()
                        )
                    ),
                    "published batch result"
                );
            requireBatchResult(
                publishedResult,
                identity,
                ArtifactStorePort.V2BatchState.COMPLETED,
                "published batch"
            );
            assertOwned(command);

            BimLwV2PublicationRepository.PublicationResult ready =
                Objects.requireNonNull(
                    readyPublisher.publish(
                        new BimLwV2PublicationRepository.PublishReadyCommand(
                            artifactSetId,
                            claim.attemptId(),
                            claim.leaseEpoch(),
                            claim.fencingToken(),
                            identity.readyEventId().toString(),
                            identity.idempotencyKey().value()
                        )
                    ),
                    "READY publication"
                );
            return new CandidatePublicationResult(
                identity,
                artifactSetId,
                ready
            );
        } catch (RuntimeException uncertainFailure) {
            throw BimLwV2PublicationException.outcomeUnknown(
                uncertainFailure
            );
        }
    }

    private BimArtifactSemanticValidator.PayloadReader
    leaseCheckedPayloadReader(
        Command command,
        ArtifactStorePort.V2PayloadStageResult payloadStage
    ) {
        ExactStagedV2PayloadReader delegate = new ExactStagedV2PayloadReader(
            artifactStore,
            payloadStage
        );
        return payload -> {
            assertOwned(command);
            BimArtifactSemanticValidator.PayloadContent content =
                delegate.open(payload);
            try {
                assertOwned(command);
                return content;
            } catch (RuntimeException lostOwnership) {
                closeQuietly(content);
                throw lostOwnership;
            }
        };
    }

    private BimArtifactSemanticValidator.FragmentsProbe
    leaseCheckedFragmentsProbe(
        Command command
    ) {
        return snapshot -> {
            assertOwned(command);
            BimArtifactSemanticValidator.FragmentsProbeResult result = command
                .fragmentsProbe()
                .inspect(snapshot);
            assertOwned(command);
            return result;
        };
    }

    private void assertOwned(Command command) {
        try {
            command.ownershipProbe().assertOwned();
            contextRepository.assertStillOwned(command.claim());
            command.ownershipProbe().assertOwned();
        } catch (BimLwV2PublicationException classified) {
            throw classified;
        } catch (RuntimeException ownershipFailure) {
            throw BimLwV2PublicationException.ownershipLost(
                ownershipFailure
            );
        }
    }

    private BimLwV2AttemptContext loadOwnedContext(
        BimLwV2AttemptClaim claim
    ) {
        try {
            return Objects.requireNonNull(
                contextRepository.loadForPublication(claim),
                "attempt context"
            );
        } catch (BimLwV2PublicationException classified) {
            throw classified;
        } catch (RuntimeException ownershipFailure) {
            throw BimLwV2PublicationException.ownershipLost(
                ownershipFailure
            );
        }
    }

    private static void requireStageIdentity(
        ArtifactStorePort.V2PayloadStageResult stage,
        BimLwV2OperationIdentityFactory.OperationIdentity identity
    ) {
        if (
            !identity.batchHandle().equals(stage.batchHandle())
                || !identity.attemptHandle().equals(stage.attemptHandle())
                || !identity.idempotencyKey().equals(stage.idempotencyKey())
        ) {
            throw new IllegalStateException(
                "BIM-LW payload stage returned another operation identity"
            );
        }
    }

    private static void requireSealIdentity(
        ArtifactStorePort.V2ManifestSealCommand seal,
        BimLwV2OperationIdentityFactory.OperationIdentity identity
    ) {
        if (
            seal == null
                || !identity.batchHandle().equals(seal.batchHandle())
                || !identity.attemptHandle().equals(seal.attemptHandle())
                || !identity.idempotencyKey().equals(seal.idempotencyKey())
        ) {
            throw new IllegalStateException(
                "BIM-LW manifest seal returned another operation identity"
            );
        }
    }

    private static ArtifactStorePort.V2ArtifactBatch requireBatchResult(
        ArtifactStorePort.V2BatchResult result,
        BimLwV2OperationIdentityFactory.OperationIdentity identity,
        ArtifactStorePort.V2BatchState expectedState,
        String boundary
    ) {
        ArtifactStorePort.V2ArtifactBatch batch = result.artifactBatch();
        if (
            result.state() != expectedState
                || !identity.batchHandle().equals(result.batchHandle())
                || !identity.attemptHandle().equals(result.attemptHandle())
                || batch == null
                || !identity.batchHandle().equals(batch.batchHandle())
                || !identity.attemptHandle().equals(batch.attemptHandle())
        ) {
            throw new IllegalStateException(
                "BIM-LW " + boundary + " evidence is not exact"
            );
        }
        return batch;
    }

    private static void closeQuietly(
        BimArtifactSemanticValidator.PayloadContent content
    ) {
        try {
            content.inputStream().close();
        } catch (Exception ignored) {
            // The ownership failure remains authoritative.
        }
    }

    public record Command(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        Path packageRoot,
        BimArtifactSemanticValidator.FragmentsProbe fragmentsProbe,
        OwnershipProbe ownershipProbe
    ) {

        public Command(
            BimLwV2AttemptClaim claim,
            String leaseOwner,
            Path packageRoot,
            BimArtifactSemanticValidator.FragmentsProbe fragmentsProbe
        ) {
            this(
                claim,
                leaseOwner,
                packageRoot,
                fragmentsProbe,
                () -> {}
            );
        }

        public Command {
            claim = Objects.requireNonNull(claim, "claim");
            leaseOwner = requireText(leaseOwner, "leaseOwner");
            packageRoot = Objects.requireNonNull(
                packageRoot,
                "packageRoot"
            );
            fragmentsProbe = Objects.requireNonNull(
                fragmentsProbe,
                "fragmentsProbe"
            );
            ownershipProbe = Objects.requireNonNull(
                ownershipProbe,
                "ownershipProbe"
            );
        }

        @Override
        public String toString() {
            return "Command[claim=" + claim
                + ", leaseOwner=<redacted>"
                + ", packageRoot=<redacted>, fragmentsProbe=<redacted>"
                + ", ownershipProbe=<redacted>]";
        }
    }

    @FunctionalInterface
    private interface ReadyPublisher {
        BimLwV2PublicationRepository.PublicationResult publish(BimLwV2PublicationRepository.PublishReadyCommand command);
    }

    @FunctionalInterface
    public interface OwnershipProbe {
        void assertOwned();
    }

    public record CandidatePublicationResult(
        BimLwV2OperationIdentityFactory.OperationIdentity operationIdentity,
        long artifactSetId,
        BimLwV2PublicationRepository.PublicationResult readyPublication
    ) {

        public CandidatePublicationResult {
            operationIdentity = Objects.requireNonNull(
                operationIdentity,
                "operationIdentity"
            );
            if (artifactSetId <= 0) {
                throw new IllegalArgumentException(
                    "artifactSetId must be positive"
                );
            }
            readyPublication = Objects.requireNonNull(
                readyPublication,
                "readyPublication"
            );
        }
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
