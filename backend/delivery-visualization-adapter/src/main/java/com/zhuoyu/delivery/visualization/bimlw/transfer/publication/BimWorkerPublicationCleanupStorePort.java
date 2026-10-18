package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import java.time.Instant;
import java.util.Objects;

/** Transactional status and one-time cleanup authorization ledger. */
public interface BimWorkerPublicationCleanupStorePort {

    PublicationSnapshot status(StatusQuery query);

    IssuedAuthorization issue(IssueCommand command);

    Acknowledgement acknowledge(AcknowledgeCommand command);

    record StatusQuery(
        String commandHandle,
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        Instant now
    ) {
        public StatusQuery {
            commandHandle = handle(commandHandle, "bimcmd_");
            authenticatedNodeId = handle(authenticatedNodeId, "bimnode_");
            binding = Objects.requireNonNull(binding, "binding");
            now = Objects.requireNonNull(now, "now");
        }
    }

    record IssueCommand(
        String attemptHandle,
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String requestId,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public IssueCommand {
            attemptHandle = handle(attemptHandle, "bimattempt_");
            authenticatedNodeId = handle(authenticatedNodeId, "bimnode_");
            binding = Objects.requireNonNull(binding, "binding");
            requestId = handle(requestId, "bimrequest_");
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            if (!expiresAt.isAfter(issuedAt)) {
                throw new IllegalArgumentException(
                    "cleanup authorization expiry is invalid"
                );
            }
        }

        @Override
        public String toString() {
            return "IssueCommand[attemptHandle="
                + attemptHandle
                + ", authenticatedNodeId="
                + authenticatedNodeId
                + ", binding="
                + binding
                + ", requestId="
                + requestId
                + ", issuedAt="
                + issuedAt
                + ", expiresAt="
                + expiresAt
                + "]";
        }
    }

    record AcknowledgeCommand(
        String attemptHandle,
        String authenticatedNodeId,
        BimWorkerPublicationContracts.CleanupAcknowledgementRequest request,
        String receiptHandle,
        Instant receivedAt
    ) {
        public AcknowledgeCommand {
            attemptHandle = handle(attemptHandle, "bimattempt_");
            authenticatedNodeId = handle(authenticatedNodeId, "bimnode_");
            request = Objects.requireNonNull(request, "request");
            receiptHandle = handle(receiptHandle, "bimcleanupack_");
            receivedAt = Objects.requireNonNull(receivedAt, "receivedAt");
        }
    }

    enum RemoteState {
        PENDING,
        ACCEPTED,
        REJECTED,
        OUTCOME_UNKNOWN
    }

    record PublicationSnapshot(
        BimWorkerProtocolV1.WorkerBinding binding,
        RemoteState state,
        String publicationHandle,
        String batchHandle,
        String artifactSetDigest,
        String safeReasonCode
    ) {
        public PublicationSnapshot {
            binding = Objects.requireNonNull(binding, "binding");
            state = Objects.requireNonNull(state, "state");
            if (publicationHandle != null) {
                publicationHandle = handle(
                    publicationHandle,
                    "bimpublication_"
                );
            }
            batchHandle = handle(batchHandle, "bimbatch_");
            artifactSetDigest = digest(artifactSetDigest);
            safeReasonCode = Objects.requireNonNull(
                safeReasonCode,
                "safeReasonCode"
            );
        }
    }

    record IssuedAuthorization(
        String authorizationHandle,
        String cleanupCredential,
        BimWorkerProtocolV1.WorkerBinding binding,
        String publicationHandle,
        String batchHandle,
        String artifactSetDigest,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public IssuedAuthorization {
            authorizationHandle = handle(
                authorizationHandle,
                "bimcleanupauth_"
            );
            cleanupCredential = handle(
                cleanupCredential,
                "bimcleanup_"
            );
            binding = Objects.requireNonNull(binding, "binding");
            publicationHandle = handle(
                publicationHandle,
                "bimpublication_"
            );
            batchHandle = handle(batchHandle, "bimbatch_");
            artifactSetDigest = digest(artifactSetDigest);
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            if (!expiresAt.isAfter(issuedAt)) {
                throw new IllegalArgumentException(
                    "cleanup authorization expiry is invalid"
                );
            }
        }

        @Override
        public String toString() {
            return "IssuedAuthorization[authorizationHandle="
                + authorizationHandle
                + ", cleanupCredential=<redacted>, binding="
                + binding
                + ", publicationHandle="
                + publicationHandle
                + ", batchHandle="
                + batchHandle
                + ", artifactSetDigest="
                + artifactSetDigest
                + ", issuedAt="
                + issuedAt
                + ", expiresAt="
                + expiresAt
                + "]";
        }
    }

    record Acknowledgement(
        String authorizationHandle,
        String receiptHandle,
        BimWorkerPublicationContracts.CleanupResult result
    ) {
        public Acknowledgement {
            authorizationHandle = handle(
                authorizationHandle,
                "bimcleanupauth_"
            );
            receiptHandle = handle(receiptHandle, "bimcleanupack_");
            result = Objects.requireNonNull(result, "result");
        }
    }

    private static String handle(String value, String prefix) {
        if (value == null
            || !value.matches(java.util.regex.Pattern.quote(prefix)
                + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException("opaque handle is invalid");
        }
        return value;
    }

    private static String digest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("digest is invalid");
        }
        return value;
    }
}
