package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.CleanupAcknowledgementRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.CleanupAcknowledgementResponse;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.CleanupAuthorization;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.PublicationDisposition;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.PublicationProblem;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.PublicationState;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.PublicationStatusRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts.PublicationStatusResponse;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Supplier;

/** Certificate-bound publication reconciliation and cleanup protocol. */
public final class BimWorkerPublicationCleanupService {

    private final BimWorkerPublicationCleanupStorePort store;
    private final Clock clock;
    private final Duration cleanupTtl;
    private final Supplier<String> acknowledgementHandles;

    public BimWorkerPublicationCleanupService(
        BimWorkerPublicationCleanupStorePort store,
        Clock clock,
        Duration cleanupTtl
    ) {
        this(
            store,
            clock,
            cleanupTtl,
            randomHandles("bimcleanupack_")
        );
    }

    BimWorkerPublicationCleanupService(
        BimWorkerPublicationCleanupStorePort store,
        Clock clock,
        Duration cleanupTtl,
        Supplier<String> acknowledgementHandles
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.cleanupTtl = Objects.requireNonNull(cleanupTtl, "cleanupTtl");
        if (cleanupTtl.isZero()
            || cleanupTtl.isNegative()
            || cleanupTtl.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException(
                "cleanup authorization TTL must be between zero and one hour"
            );
        }
        this.acknowledgementHandles = Objects.requireNonNull(
            acknowledgementHandles,
            "acknowledgementHandles"
        );
    }

    public PublicationStatusResponse status(
        String commandHandle,
        PublicationStatusRequest request,
        String authenticatedNodeId
    ) {
        PublicationStatusRequest safe = Objects.requireNonNull(
            request,
            "request"
        );
        Instant now = clock.instant();
        var snapshot = store.status(
            new BimWorkerPublicationCleanupStorePort.StatusQuery(
                commandHandle,
                authenticatedNodeId,
                safe.binding(),
                now
            )
        );
        requireBinding(safe.binding(), snapshot.binding());
        PublicationState state = switch (snapshot.state()) {
            case PENDING -> PublicationState.ARTIFACT_SET_VERIFIED;
            case ACCEPTED -> PublicationState.READY_PUBLISHED;
            case REJECTED -> PublicationState.FAILED;
            case OUTCOME_UNKNOWN -> PublicationState.OUTCOME_UNKNOWN;
        };
        PublicationProblem problem = switch (snapshot.state()) {
            case REJECTED -> new PublicationProblem(
                safeProblemCode(snapshot.safeReasonCode(), "PUBLICATION_REJECTED"),
                "publication was rejected",
                PublicationDisposition.STOP,
                false,
                false
            );
            case OUTCOME_UNKNOWN -> new PublicationProblem(
                safeProblemCode(
                    snapshot.safeReasonCode(),
                    "PUBLICATION_OUTCOME_UNKNOWN"
                ),
                "publication outcome must be reconciled",
                PublicationDisposition.RECONCILE,
                false,
                true
            );
            default -> null;
        };
        return new PublicationStatusResponse(
            safe.metadata(),
            snapshot.binding(),
            state,
            snapshot.publicationHandle(),
            snapshot.batchHandle(),
            snapshot.artifactSetDigest(),
            problem,
            null,
            now
        );
    }

    public CleanupAuthorization authorize(
        String attemptHandle,
        PublicationStatusRequest request,
        String authenticatedNodeId
    ) {
        PublicationStatusRequest safe = Objects.requireNonNull(
            request,
            "request"
        );
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(cleanupTtl);
        var issued = store.issue(
            new BimWorkerPublicationCleanupStorePort.IssueCommand(
                attemptHandle,
                authenticatedNodeId,
                safe.binding(),
                safe.metadata().requestId(),
                issuedAt,
                expiresAt
            )
        );
        requireBinding(safe.binding(), issued.binding());
        return new CleanupAuthorization(
            issued.authorizationHandle(),
            issued.cleanupCredential(),
            issued.binding(),
            issued.publicationHandle(),
            issued.batchHandle(),
            issued.artifactSetDigest(),
            issued.issuedAt(),
            issued.expiresAt()
        );
    }

    public CleanupAcknowledgementResponse acknowledge(
        String attemptHandle,
        CleanupAcknowledgementRequest request,
        String authenticatedNodeId
    ) {
        CleanupAcknowledgementRequest safe = Objects.requireNonNull(
            request,
            "request"
        );
        Instant now = clock.instant();
        var acknowledged = store.acknowledge(
            new BimWorkerPublicationCleanupStorePort.AcknowledgeCommand(
                attemptHandle,
                authenticatedNodeId,
                safe,
                acknowledgementHandles.get(),
                now
            )
        );
        return new CleanupAcknowledgementResponse(
            safe.metadata(),
            acknowledged.authorizationHandle(),
            acknowledged.receiptHandle(),
            acknowledged.result(),
            now
        );
    }

    private static void requireBinding(
        Object expected,
        Object actual
    ) {
        if (!Objects.equals(expected, actual)) {
            throw new IllegalStateException(
                "publication cleanup binding is not exact"
            );
        }
    }

    private static String safeProblemCode(String value, String fallback) {
        return value != null && value.matches("[A-Z][A-Z0-9_]{0,95}")
            ? value
            : fallback;
    }

    private static Supplier<String> randomHandles(String prefix) {
        SecureRandom random = new SecureRandom();
        return () -> {
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            return prefix + HexFormat.of().formatHex(bytes);
        };
    }
}
