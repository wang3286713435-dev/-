package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2PublicationException;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializationException;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Executes one already-owned IFC attempt from exact source snapshot through
 * candidate publication. Job planning, claiming, scheduling, and Spring wiring
 * intentionally remain outside this boundary.
 */
public final class BimLwV2AttemptExecutionService {

    private static final String SUPPORTED_PROVIDER = "IFC_OPEN_SOURCE";
    private static final String SUPPORTED_PROFILE = "BIM_VIEW";
    private static final Set<String> IFC_MIME_TYPES = Set.of(
        "application/x-step",
        "application/ifc",
        "model/ifc"
    );

    private final BimLwV2AttemptContextPort contexts;
    private final BimLwV2AttemptLifecyclePort lifecycle;
    private final BimLwV2LocalAttemptCleanupPort localCleanup;
    private final BimLwV2SourceMaterializationPort sources;
    private final BimLwV2IfcWorkerRuntimePort runtime;
    private final BimLwV2CandidatePublicationPort publisher;
    private final BimLwV2LeaseHeartbeat.Factory heartbeatFactory;

    public BimLwV2AttemptExecutionService(
        BimLwV2AttemptContextPort contexts,
        BimLwV2AttemptLifecyclePort lifecycle,
        BimLwV2LocalAttemptCleanupPort localCleanup,
        BimLwV2SourceMaterializationPort sources,
        BimLwV2IfcWorkerRuntimePort runtime,
        BimLwV2CandidatePublicationPort publisher,
        BimLwV2LeaseHeartbeat.Factory heartbeatFactory
    ) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.localCleanup = Objects.requireNonNull(
            localCleanup,
            "localCleanup"
        );
        this.sources = Objects.requireNonNull(sources, "sources");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.heartbeatFactory = Objects.requireNonNull(
            heartbeatFactory,
            "heartbeatFactory"
        );
    }

    public ExecutionResult execute(Command command) {
        Command safe = Objects.requireNonNull(command, "command");
        BimLwV2AttemptContext context = loadExactContext(safe.claim());
        if (context.sourceSizeBytes() > BimSourceMaterializer.MAX_SOURCE_BYTES) {
            throw failOwned(
                safe,
                new Failure(
                    "BIM_LW_EXECUTION_SOURCE_TOO_LARGE",
                    "BIM-LW source exceeds the execution input budget",
                    BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL,
                    new IllegalArgumentException(
                        "BIM-LW source exceeds the execution input budget"
                    )
                )
            );
        }
        try {
            requireSupportedTarget(context);
        } catch (RuntimeException unsupported) {
            throw failOwned(
                safe,
                new Failure(
                    "BIM_LW_EXECUTION_TARGET_UNSUPPORTED",
                    "BIM-LW execution target is unsupported",
                    BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL,
                    unsupported
                )
            );
        }

        BimLwV2LeaseHeartbeat.Handle heartbeat;
        try {
            heartbeat = heartbeatFactory.start(
                safe.claim(),
                safe.leaseOwner(),
                safe.leaseSeconds()
            );
        } catch (BimLwV2AttemptOwnershipLostException ownershipLost) {
            throw ownershipLost;
        } catch (RuntimeException schedulingFailure) {
            throw failOwned(
                safe,
                new Failure(
                    "BIM_LW_HEARTBEAT_START_FAILED",
                    "BIM-LW heartbeat could not be started",
                    BimLwV2AttemptLifecyclePort
                        .FailureDisposition.RETRYABLE,
                    schedulingFailure
                )
            );
        }

        try (heartbeat) {
            BimLwV2AttemptOwnershipProbe ownershipProbe = ownershipProbe(
                heartbeat,
                safe.claim()
            );
            try {
                executeOwned(safe, context, ownershipProbe);
                return new ExecutionResult(
                    safe.claim().attemptId(),
                    safe.claim().jobId()
                );
            } catch (BimLwV2PublicationException publicationFailure) {
                throw handlePublicationFailure(
                    safe,
                    publicationFailure,
                    ownershipProbe
                );
            } catch (BimSourceMaterializationException sourceFailure) {
                throw handleSourceFailure(
                    safe,
                    sourceFailure,
                    ownershipProbe
                );
            } catch (BimLwV2IfcWorkerRuntimeException runtimeFailure) {
                throw handleRuntimeFailure(
                    safe,
                    runtimeFailure,
                    ownershipProbe
                );
            } catch (BimLwV2AttemptOwnershipLostException ownershipLost) {
                throw ownershipLost;
            } catch (RuntimeException unexpectedFailure) {
                throw failOwned(
                    safe,
                    new Failure(
                        "BIM_LW_IFC_RUNTIME_FAILED",
                        "BIM-LW IFC candidate runtime failed",
                        BimLwV2AttemptLifecyclePort
                            .FailureDisposition.RETRYABLE,
                        unexpectedFailure
                    ),
                    ownershipProbe
                );
            }
        }
    }

    private void executeOwned(
        Command command,
        BimLwV2AttemptContext context,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {
        ownershipProbe.assertOwned();
        BimLwV2LocalAttemptCleanupPort.Registration cleanupRegistration =
            localCleanup.register(command.claim());
        boolean publicationCompleted = false;
        try (BimLwV2SourceMaterializationPort.MaterializedSource source =
            sources.materializeOwned(
                sourceRequest(context, command.claim()),
                command.newAttemptRoot(),
                ownershipProbe,
                cleanupRegistration
            )) {
            Path attemptRoot = normalized(source.attemptRoot());
            Path expectedAttemptRoot = normalized(command.newAttemptRoot());
            Path sourcePath = normalized(source.sourcePath());
            if (!attemptRoot.equals(expectedAttemptRoot)
                || !sourcePath.startsWith(attemptRoot.resolve("input"))) {
                throw new BimLwV2IfcWorkerRuntimeException(
                    "BIM_LW_SOURCE_SCOPE_INVALID",
                    "BIM-LW materialized source scope is invalid",
                    BimLwV2IfcWorkerRuntimeException.Disposition.FINAL,
                    new IllegalStateException("materialized source scope mismatch")
                );
            }

            Path outputRoot = attemptRoot.resolve("output");
            ownershipProbe.assertOwned();
            BimLwV2IfcWorkerRuntimePort.ModelIdentity modelIdentity =
                modelIdentity(context);
            BimLwV2IfcWorkerRuntimePort.CandidateResult candidate =
                Objects.requireNonNull(
                    runtime.execute(
                        new BimLwV2IfcWorkerRuntimePort.Command(
                            sourcePath,
                            outputRoot,
                            modelIdentity,
                            context.desiredTarget(),
                            ownershipProbe,
                            source.localSourceIdentity(),
                            BimLwV2ContainerExecutionScope
                                .forPersistentAttempt(
                                    command.claim().attemptId(),
                                    command.claim().leaseEpoch(),
                                    command.claim().fencingToken(),
                                    command.leaseOwner(),
                                    modelIdentity
                                )
                        )
                    ),
                    "IFC candidate"
                );
            ownershipProbe.assertOwned();
            Path packageRoot = normalized(candidate.packageRoot());
            if (!packageRoot.startsWith(outputRoot)) {
                throw new BimLwV2IfcWorkerRuntimeException(
                    "BIM_LW_RUNTIME_OUTPUT_SCOPE_INVALID",
                    "BIM-LW IFC runtime output scope is invalid",
                    BimLwV2IfcWorkerRuntimeException.Disposition.FINAL,
                    new IllegalStateException("runtime output scope mismatch")
                );
            }

            publisher.publish(
                new BimLwV2CandidatePublicationPort.Command(
                    command.claim(),
                    command.leaseOwner(),
                    packageRoot,
                    candidate.fragmentsProbe(),
                    ownershipProbe
                )
            );
            publicationCompleted = true;
        } catch (RuntimeException executionOrCleanupFailure) {
            deferLocalCleanup(cleanupRegistration);
            if (publicationCompleted) {
                return;
            }
            throw executionOrCleanupFailure;
        }
        try {
            localCleanup.complete(cleanupRegistration);
        } catch (RuntimeException completionFailure) {
            deferLocalCleanup(cleanupRegistration);
            if (!publicationCompleted) {
                throw completionFailure;
            }
        }
    }

    private void deferLocalCleanup(
        BimLwV2LocalAttemptCleanupPort.Registration registration
    ) {
        try {
            localCleanup.defer(
                registration,
                "BIM_LW_LOCAL_CLEANUP_REQUIRED"
            );
        } catch (RuntimeException ignored) {
            // Registration is committed before source materialization. A
            // best-effort error annotation must never replace the original
            // failure or rewrite an already-published READY outcome.
        }
    }

    private BimLwV2AttemptContext loadExactContext(
        BimLwV2AttemptClaim claim
    ) {
        try {
            BimLwV2AttemptContext context = Objects.requireNonNull(
                contexts.loadForExecution(claim),
                "attempt context"
            );
            boolean exact = context.attemptId() == claim.attemptId()
                && context.jobId() == claim.jobId()
                && context.leaseEpoch() == claim.leaseEpoch()
                && constantTimeEquals(
                    context.fencingToken(),
                    claim.fencingToken()
                );
            if (!exact) {
                throw new IllegalStateException(
                    "BIM-LW execution context does not match the claim"
                );
            }
            return context;
        } catch (BimLwV2AttemptOwnershipLostException ownershipLost) {
            throw ownershipLost;
        } catch (RuntimeException unavailableOrStale) {
            throw new BimLwV2AttemptOwnershipLostException(
                unavailableOrStale
            );
        }
    }

    private void requireSupportedTarget(BimLwV2AttemptContext context) {
        String mimeType = normalizedMimeType(context.sourceMimeType());
        boolean supported = SUPPORTED_PROVIDER.equals(context.providerId())
            && SUPPORTED_PROFILE.equals(context.desiredProfile())
            && BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
                context.packageSchemaVersion()
            )
            && IFC_MIME_TYPES.contains(mimeType)
            && context.desiredTarget() != null;
        if (!supported) {
            throw new IllegalArgumentException(
                "BIM-LW execution target is unsupported"
            );
        }
    }

    private BimLwV2AttemptOwnershipProbe ownershipProbe(
        BimLwV2LeaseHeartbeat.Handle heartbeat,
        BimLwV2AttemptClaim claim
    ) {
        return () -> {
            heartbeat.assertOwned();
            try {
                contexts.assertStillOwned(claim);
            } catch (BimLwV2AttemptOwnershipLostException ownershipLost) {
                throw ownershipLost;
            } catch (RuntimeException staleClaim) {
                throw new BimLwV2AttemptOwnershipLostException(staleClaim);
            }
            heartbeat.assertOwned();
        };
    }

    private RuntimeException handlePublicationFailure(
        Command command,
        BimLwV2PublicationException failure,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {
        if (
            failure.boundary()
                == BimLwV2PublicationException.Boundary.OUTCOME_UNKNOWN
        ) {
            BimLwV2AttemptExecutionException uncertain =
                new BimLwV2AttemptExecutionException(
                    failure.code(),
                    "BIM-LW candidate publication outcome is unknown",
                    BimLwV2AttemptExecutionException
                        .Resolution.OUTCOME_UNKNOWN,
                    failure
                );
            try {
                lifecycle.markOutcomeUnknown(command.claim());
            } catch (RuntimeException transitionFailure) {
                uncertain.addSuppressed(transitionFailure);
            }
            return uncertain;
        }
        if (failure.ownershipLost()) {
            return new BimLwV2AttemptOwnershipLostException(failure);
        }
        BimLwV2AttemptOwnershipLostException ownershipLost =
            ownershipLossIn(failure);
        if (ownershipLost != null) {
            return ownershipLost;
        }
        return failOwned(
            command,
            new Failure(
                failure.code(),
                "BIM-LW candidate publication failed",
                failure.disposition()
                        == BimLwV2PublicationException.Disposition.FINAL
                    ? BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL
                    : BimLwV2AttemptLifecyclePort
                        .FailureDisposition.RETRYABLE,
                failure
            ),
            ownershipProbe
        );
    }

    private RuntimeException handleSourceFailure(
        Command command,
        BimSourceMaterializationException failure,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {
        if ("BIM_SOURCE_OWNERSHIP_LOST".equals(failure.code())) {
            BimLwV2AttemptOwnershipLostException ownershipLost =
                ownershipLossIn(failure);
            return ownershipLost != null
                ? ownershipLost
                : new BimLwV2AttemptOwnershipLostException(failure);
        }
        return failOwned(
            command,
            new Failure(
                failure.code(),
                "BIM-LW source materialization failed",
                finalSourceFailure(failure.code())
                    ? BimLwV2AttemptLifecyclePort.FailureDisposition.FINAL
                    : BimLwV2AttemptLifecyclePort
                        .FailureDisposition.RETRYABLE,
                failure
            ),
            ownershipProbe
        );
    }

    private RuntimeException handleRuntimeFailure(
        Command command,
        BimLwV2IfcWorkerRuntimeException failure,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {
        if (
            failure.disposition()
                == BimLwV2IfcWorkerRuntimeException.Disposition.OWNERSHIP_LOST
        ) {
            BimLwV2AttemptOwnershipLostException ownershipLost =
                ownershipLossIn(failure);
            return ownershipLost != null
                ? ownershipLost
                : new BimLwV2AttemptOwnershipLostException(failure);
        }
        return failOwned(
            command,
            new Failure(
                failure.code(),
                "BIM-LW IFC candidate runtime failed",
                failure.disposition()
                    == BimLwV2IfcWorkerRuntimeException.Disposition.FINAL
                        ? BimLwV2AttemptLifecyclePort
                            .FailureDisposition.FINAL
                        : BimLwV2AttemptLifecyclePort
                            .FailureDisposition.RETRYABLE,
                failure
            ),
            ownershipProbe
        );
    }

    private BimLwV2AttemptExecutionException failOwned(
        Command command,
        Failure failure,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {
        ownershipProbe.assertOwned();
        return failOwned(command, failure);
    }

    private BimLwV2AttemptExecutionException failOwned(
        Command command,
        Failure failure
    ) {
        BimLwV2AttemptExecutionException executionFailure =
            new BimLwV2AttemptExecutionException(
                failure.code(),
                failure.safeMessage(),
                BimLwV2AttemptExecutionException.Resolution.OWNED_FAILURE,
                failure.cause()
            );
        try {
            lifecycle.failOwnedAttempt(
                command.claim(),
                command.leaseOwner(),
                failure.disposition(),
                failure.code(),
                failure.safeMessage()
            );
        } catch (RuntimeException transitionFailure) {
            executionFailure.addSuppressed(transitionFailure);
        }
        return executionFailure;
    }

    private static BimLwV2SourceMaterializationPort.SourceRequest
    sourceRequest(
        BimLwV2AttemptContext context,
        BimLwV2AttemptClaim claim
    ) {
        return new BimLwV2SourceMaterializationPort.SourceRequest(
            claim.attemptId(),
            claim.jobId(),
            claim.leaseEpoch(),
            claim.fencingToken(),
            BimLwV2SourceMaterializationPort.SOURCE_AUDIENCE,
            context.projectId(),
            context.fileId(),
            context.revisionId(),
            context.sourceRevisionObjectId(),
            context.sourceObjectVersionId(),
            context.sourceStorageObjectId(),
            context.sourcePhysicalObjectVersionId(),
            context.sourceChecksum(),
            context.sourceSizeBytes(),
            context.sourceMimeType(),
            "IFC"
        );
    }

    private static BimLwV2IfcWorkerRuntimePort.ModelIdentity modelIdentity(
        BimLwV2AttemptContext context
    ) {
        return new BimLwV2IfcWorkerRuntimePort.ModelIdentity(
            context.projectId(),
            context.modelId(),
            context.fileId(),
            context.canonicalAssetUuid(),
            context.revisionId(),
            context.sourceRevisionObjectId(),
            context.sourceObjectVersionId(),
            context.sourceChecksum(),
            context.sourceSizeBytes(),
            context.sourceMimeType()
        );
    }

    private static boolean finalSourceFailure(String code) {
        return Set.of(
            "BIM_SOURCE_IDENTITY_MISMATCH",
            "BIM_SOURCE_SIZE_MISMATCH",
            "BIM_SOURCE_CHECKSUM_MISMATCH",
            "BIM_SOURCE_HEADER_INVALID",
            "BIM_SOURCE_SNAPSHOT_INVALID"
        ).contains(code);
    }

    private static BimLwV2AttemptOwnershipLostException ownershipLossIn(
        Throwable failure
    ) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof BimLwV2AttemptOwnershipLostException lost) {
                return lost;
            }
            current = current.getCause();
        }
        return null;
    }

    private static Path normalized(Path path) {
        return Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
    }

    private static String normalizedMimeType(String mimeType) {
        String safe = mimeType == null
            ? ""
            : mimeType.trim().toLowerCase(Locale.ROOT);
        int parameters = safe.indexOf(';');
        return parameters < 0 ? safe : safe.substring(0, parameters).trim();
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.UTF_8),
            right.getBytes(StandardCharsets.UTF_8)
        );
    }

    public record Command(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        long leaseSeconds,
        Path newAttemptRoot
    ) {

        public Command {
            claim = Objects.requireNonNull(claim, "claim");
            leaseOwner = requireText(leaseOwner, "leaseOwner");
            if (leaseSeconds < 1L || leaseSeconds > 3600L) {
                throw new IllegalArgumentException(
                    "BIM-LW lease duration is invalid"
                );
            }
            newAttemptRoot = Objects.requireNonNull(
                newAttemptRoot,
                "newAttemptRoot"
            );
        }

        @Override
        public String toString() {
            return "Command[claim=" + claim
                + ", leaseOwner=<redacted>, leaseSeconds=" + leaseSeconds
                + ", newAttemptRoot=<redacted>]";
        }
    }

    public record ExecutionResult(long attemptId, long jobId) {
        public ExecutionResult {
            if (attemptId <= 0L || jobId <= 0L) {
                throw new IllegalArgumentException(
                    "BIM-LW execution result ids must be positive"
                );
            }
        }
    }

    private record Failure(
        String code,
        String safeMessage,
        BimLwV2AttemptLifecyclePort.FailureDisposition disposition,
        RuntimeException cause
    ) {}

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
