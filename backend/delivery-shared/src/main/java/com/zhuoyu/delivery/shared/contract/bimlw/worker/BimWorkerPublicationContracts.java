package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/** Publication and remote-workspace cleanup contracts for one BIM attempt. */
public final class BimWorkerPublicationContracts {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern FAILURE_CODE = Pattern.compile(
        "[A-Z][A-Z0-9_]{0,95}"
    );

    private BimWorkerPublicationContracts() {
    }

    public enum PublicationState {
        UPLOAD_COMPLETE,
        VERIFYING,
        ARTIFACT_SET_VERIFIED,
        PUBLISHING,
        CANDIDATE_PUBLISHED,
        READY_PUBLISHED,
        OUTCOME_UNKNOWN,
        FAILED,
        CANCELED,
        SUPERSEDED;

        public boolean permitsCleanupAuthorization() {
            return this == CANDIDATE_PUBLISHED || this == READY_PUBLISHED;
        }
    }

    public enum CleanupResult {
        DELETED,
        ALREADY_ABSENT,
        FAILED
    }

    public enum PublicationDisposition {
        RETRY,
        RECONCILE,
        STOP
    }

    public record PublicationProblem(
        String rawCode,
        String message,
        PublicationDisposition disposition,
        boolean ownershipLost,
        boolean outcomeUnknown
    ) {
        public PublicationProblem {
            if (rawCode == null || !FAILURE_CODE.matcher(rawCode).matches()) {
                throw new IllegalArgumentException(
                    "rawCode must be a stable uppercase protocol code"
                );
            }
            message = requireSafeText(message, "message", 512);
            disposition = Objects.requireNonNull(
                disposition,
                "disposition"
            );
            if (outcomeUnknown
                != (disposition == PublicationDisposition.RECONCILE)) {
                throw new IllegalArgumentException(
                    "outcomeUnknown requires the RECONCILE disposition"
                );
            }
            if (ownershipLost
                && disposition != PublicationDisposition.STOP) {
                throw new IllegalArgumentException(
                    "ownershipLost requires the STOP disposition"
                );
            }
        }
    }

    public record PublicationStatusRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding
    ) {
        public PublicationStatusRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
        }
    }

    public record CleanupAuthorization(
        String authorizationHandle,
        String cleanupCredential,
        BimWorkerProtocolV1.WorkerBinding binding,
        String publicationHandle,
        String batchHandle,
        String artifactSetDigest,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public CleanupAuthorization {
            authorizationHandle = BimWorkerProtocolV1.requireHandle(
                authorizationHandle,
                "bimcleanupauth_",
                "authorizationHandle"
            );
            cleanupCredential = BimWorkerProtocolV1.requireCredential(
                cleanupCredential,
                "bimcleanup_",
                "cleanupCredential"
            );
            binding = Objects.requireNonNull(binding, "binding");
            publicationHandle = BimWorkerProtocolV1.requireHandle(
                publicationHandle,
                "bimpublication_",
                "publicationHandle"
            );
            batchHandle = BimWorkerProtocolV1.requireHandle(
                batchHandle,
                "bimbatch_",
                "batchHandle"
            );
            artifactSetDigest = requireDigest(
                artifactSetDigest,
                "artifactSetDigest"
            );
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            if (!expiresAt.isAfter(issuedAt)) {
                throw new IllegalArgumentException(
                    "cleanup authorization must expire after issue"
                );
            }
        }

        @Override
        public String toString() {
            return "CleanupAuthorization[authorizationHandle="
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

    public record PublicationStatusResponse(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        PublicationState state,
        String publicationHandle,
        String batchHandle,
        String artifactSetDigest,
        PublicationProblem problem,
        CleanupAuthorization cleanupAuthorization,
        Instant serverTime
    ) {
        public PublicationStatusResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            state = Objects.requireNonNull(state, "state");
            boolean publicationIdentityRequired =
                state == PublicationState.CANDIDATE_PUBLISHED
                    || state == PublicationState.READY_PUBLISHED
                    || state == PublicationState.PUBLISHING
                    || state == PublicationState.OUTCOME_UNKNOWN;
            if (publicationIdentityRequired) {
                publicationHandle = BimWorkerProtocolV1.requireHandle(
                    publicationHandle,
                    "bimpublication_",
                    "publicationHandle"
                );
            } else if (publicationHandle != null) {
                throw new IllegalArgumentException(
                    "publicationHandle is only available after publication starts"
                );
            }
            batchHandle = BimWorkerProtocolV1.requireHandle(
                batchHandle,
                "bimbatch_",
                "batchHandle"
            );
            artifactSetDigest = requireDigest(
                artifactSetDigest,
                "artifactSetDigest"
            );
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
            boolean requiresProblem = state == PublicationState.FAILED
                || state == PublicationState.OUTCOME_UNKNOWN;
            if (requiresProblem != (problem != null)) {
                throw new IllegalArgumentException(
                    "only FAILED and OUTCOME_UNKNOWN require a publication problem"
                );
            }
            if (problem != null
                && (state == PublicationState.OUTCOME_UNKNOWN)
                    != problem.outcomeUnknown()) {
                throw new IllegalArgumentException(
                    "publication problem outcome must match publication state"
                );
            }
            if (cleanupAuthorization != null) {
                if (!state.permitsCleanupAuthorization()) {
                    throw new IllegalArgumentException(
                        "cleanup authorization requires a published state"
                    );
                }
                if (!binding.equals(cleanupAuthorization.binding())
                    || !publicationHandle.equals(
                        cleanupAuthorization.publicationHandle()
                    )
                    || !batchHandle.equals(
                        cleanupAuthorization.batchHandle()
                    )
                    || !artifactSetDigest.equals(
                        cleanupAuthorization.artifactSetDigest()
                    )) {
                    throw new IllegalArgumentException(
                        "cleanup authorization must match publication identity"
                    );
                }
                if (!cleanupAuthorization.expiresAt().isAfter(serverTime)) {
                    throw new IllegalArgumentException(
                        "cleanup authorization must be valid at serverTime"
                    );
                }
            }
        }
    }

    public record CleanupAcknowledgementRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authorizationHandle,
        String cleanupCredential,
        String publicationHandle,
        String batchHandle,
        String artifactSetDigest,
        CleanupResult result,
        String failureCode,
        String failureSummary,
        String cleanupEvidenceDigest,
        Instant completedAt
    ) {
        public CleanupAcknowledgementRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            authorizationHandle = BimWorkerProtocolV1.requireHandle(
                authorizationHandle,
                "bimcleanupauth_",
                "authorizationHandle"
            );
            cleanupCredential = BimWorkerProtocolV1.requireCredential(
                cleanupCredential,
                "bimcleanup_",
                "cleanupCredential"
            );
            publicationHandle = BimWorkerProtocolV1.requireHandle(
                publicationHandle,
                "bimpublication_",
                "publicationHandle"
            );
            batchHandle = BimWorkerProtocolV1.requireHandle(
                batchHandle,
                "bimbatch_",
                "batchHandle"
            );
            artifactSetDigest = requireDigest(
                artifactSetDigest,
                "artifactSetDigest"
            );
            result = Objects.requireNonNull(result, "result");
            if (result == CleanupResult.FAILED) {
                if (failureCode == null
                    || !FAILURE_CODE.matcher(failureCode).matches()) {
                    throw new IllegalArgumentException(
                        "FAILED cleanup requires a stable failureCode"
                    );
                }
                failureSummary = requireSafeText(
                    failureSummary,
                    "failureSummary",
                    512
                );
            } else if (failureCode != null || failureSummary != null) {
                throw new IllegalArgumentException(
                    "successful cleanup cannot carry failure details"
                );
            }
            cleanupEvidenceDigest = requireDigest(
                cleanupEvidenceDigest,
                "cleanupEvidenceDigest"
            );
            completedAt = Objects.requireNonNull(completedAt, "completedAt");
        }

        @Override
        public String toString() {
            return "CleanupAcknowledgementRequest[metadata="
                + metadata
                + ", binding="
                + binding
                + ", authorizationHandle="
                + authorizationHandle
                + ", cleanupCredential=<redacted>, publicationHandle="
                + publicationHandle
                + ", batchHandle="
                + batchHandle
                + ", artifactSetDigest="
                + artifactSetDigest
                + ", result="
                + result
                + ", failureCode="
                + failureCode
                + ", failureSummary="
                + failureSummary
                + ", cleanupEvidenceDigest="
                + cleanupEvidenceDigest
                + ", completedAt="
                + completedAt
                + "]";
        }
    }

    public record CleanupAcknowledgementResponse(
        BimWorkerProtocolV1.Metadata metadata,
        String authorizationHandle,
        String receiptHandle,
        CleanupResult result,
        Instant serverTime
    ) {
        public CleanupAcknowledgementResponse {
            metadata = Objects.requireNonNull(metadata, "metadata");
            authorizationHandle = BimWorkerProtocolV1.requireHandle(
                authorizationHandle,
                "bimcleanupauth_",
                "authorizationHandle"
            );
            receiptHandle = BimWorkerProtocolV1.requireHandle(
                receiptHandle,
                "bimcleanupack_",
                "receiptHandle"
            );
            result = Objects.requireNonNull(result, "result");
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }
    }

    private static String requireDigest(String value, String field) {
        if (value == null || !SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                field + " must be a lowercase SHA-256 digest"
            );
        }
        return value;
    }

    private static String requireSafeText(
        String value,
        String field,
        int maxLength
    ) {
        if (value == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        String normalized = value.trim();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new IllegalArgumentException(
                field + " must contain between one and " + maxLength
                    + " characters"
            );
        }
        if (normalized.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                field + " must not contain control characters"
            );
        }
        return normalized;
    }
}
