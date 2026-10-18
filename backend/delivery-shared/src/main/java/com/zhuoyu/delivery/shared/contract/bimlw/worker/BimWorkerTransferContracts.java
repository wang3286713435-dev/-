package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/** Contracts for one exact-source transfer from DataHub to a worker node. */
public final class BimWorkerTransferContracts {

    public static final int MAX_RANGE_BYTES = 64 * 1024 * 1024;
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    private BimWorkerTransferContracts() {
    }

    public enum TransferAction {
        MODEL_SOURCE_READ
    }

    /**
     * Wire request for one short-lived export ticket. The caller supplies only
     * the attempt credential it received during claim; authoritative source
     * identity is resolved again by DataHub.
     */
    public record ExportTicketRequest(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential
    ) {
        public ExportTicketRequest {
            metadata = Objects.requireNonNull(metadata, "metadata");
            binding = Objects.requireNonNull(binding, "binding");
            attemptCredential = BimWorkerProtocolV1.requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
        }

        @Override
        public String toString() {
            return "ExportTicketRequest[metadata="
                + metadata
                + ", binding="
                + binding
                + ", attemptCredential=<redacted>]";
        }
    }

    public record ExportTicket(
        String ticketCredential,
        String issuerInstanceHandle,
        String nodeId,
        String attemptHandle,
        TransferAction action,
        String sourceHandle,
        String sourceBindingDigest,
        long maxBytes,
        long leaseEpoch,
        String fencingTokenDigest,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public ExportTicket {
            ticketCredential = requireCredential(
                ticketCredential,
                "bimexport_",
                "ticketCredential"
            );
            issuerInstanceHandle = requireHandle(
                issuerInstanceHandle,
                "biminstance_",
                "issuerInstanceHandle"
            );
            nodeId = requireHandle(nodeId, "bimnode_", "nodeId");
            attemptHandle = requireHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            action = Objects.requireNonNull(action, "action");
            sourceHandle = requireHandle(
                sourceHandle,
                "bimsource_",
                "sourceHandle"
            );
            sourceBindingDigest = requireDigest(
                sourceBindingDigest,
                "sourceBindingDigest"
            );
            if (maxBytes <= 0L) {
                throw new IllegalArgumentException(
                    "maxBytes must be positive"
                );
            }
            leaseEpoch = requireLeaseEpoch(leaseEpoch);
            fencingTokenDigest = requireDigest(
                fencingTokenDigest,
                "fencingTokenDigest"
            );
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            Duration lifetime = Duration.between(issuedAt, expiresAt);
            if (lifetime.isZero() || lifetime.isNegative()) {
                throw new IllegalArgumentException(
                    "export ticket must expire after issue"
                );
            }
        }

        @Override
        public String toString() {
            return "ExportTicket[ticketCredential=<redacted>, nodeId="
                + nodeId
                + ", issuerInstanceHandle="
                + issuerInstanceHandle
                + ", attemptHandle="
                + attemptHandle
                + ", action="
                + action
                + ", sourceHandle="
                + sourceHandle
                + ", sourceBindingDigest="
                + sourceBindingDigest
                + ", maxBytes="
                + maxBytes
                + ", leaseEpoch="
                + leaseEpoch
                + ", fencingTokenDigest="
                + fencingTokenDigest
                + ", issuedAt="
                + issuedAt
                + ", expiresAt="
                + expiresAt
                + "]";
        }
    }

    public record TicketExchangeRequest(
        String ticketCredential,
        String issuerInstanceHandle,
        String attemptCredential,
        String nodeId,
        String attemptHandle,
        long leaseEpoch,
        String fencingTokenDigest
    ) {
        public TicketExchangeRequest {
            ticketCredential = requireCredential(
                ticketCredential,
                "bimexport_",
                "ticketCredential"
            );
            issuerInstanceHandle = requireHandle(
                issuerInstanceHandle,
                "biminstance_",
                "issuerInstanceHandle"
            );
            attemptCredential = requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
            nodeId = requireHandle(nodeId, "bimnode_", "nodeId");
            attemptHandle = requireHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            leaseEpoch = requireLeaseEpoch(leaseEpoch);
            fencingTokenDigest = requireDigest(
                fencingTokenDigest,
                "fencingTokenDigest"
            );
        }

        @Override
        public String toString() {
            return "TicketExchangeRequest[ticketCredential=<redacted>, "
                + "issuerInstanceHandle="
                + issuerInstanceHandle
                + ", attemptCredential=<redacted>, nodeId="
                + nodeId
                + ", attemptHandle="
                + attemptHandle
                + ", leaseEpoch="
                + leaseEpoch
                + ", fencingTokenDigest="
                + fencingTokenDigest
                + "]";
        }
    }

    public record TransferSession(
        String sessionCredential,
        String issuerInstanceHandle,
        String nodeId,
        String attemptHandle,
        String sourceHandle,
        long leaseEpoch,
        String fencingTokenDigest,
        String sourceBindingDigest,
        long sourceSizeBytes,
        String sourceSha256,
        int maxRangeBytes,
        long nextOffset,
        Instant issuedAt,
        Instant expiresAt
    ) {
        public TransferSession {
            sessionCredential = requireCredential(
                sessionCredential,
                "bimsession_",
                "sessionCredential"
            );
            issuerInstanceHandle = requireHandle(
                issuerInstanceHandle,
                "biminstance_",
                "issuerInstanceHandle"
            );
            nodeId = requireHandle(nodeId, "bimnode_", "nodeId");
            attemptHandle = requireHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            sourceHandle = requireHandle(
                sourceHandle,
                "bimsource_",
                "sourceHandle"
            );
            leaseEpoch = requireLeaseEpoch(leaseEpoch);
            fencingTokenDigest = requireDigest(
                fencingTokenDigest,
                "fencingTokenDigest"
            );
            sourceBindingDigest = requireDigest(
                sourceBindingDigest,
                "sourceBindingDigest"
            );
            if (sourceSizeBytes <= 0L) {
                throw new IllegalArgumentException(
                    "sourceSizeBytes must be positive"
                );
            }
            sourceSha256 = requireDigest(
                sourceSha256,
                "sourceSha256"
            );
            if (maxRangeBytes < 1 || maxRangeBytes > MAX_RANGE_BYTES) {
                throw new IllegalArgumentException(
                    "maxRangeBytes must be between one byte and 64 MiB"
                );
            }
            if (nextOffset < 0L || nextOffset > sourceSizeBytes) {
                throw new IllegalArgumentException(
                    "nextOffset must be between zero and sourceSizeBytes"
                );
            }
            issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
            expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
            Duration lifetime = Duration.between(issuedAt, expiresAt);
            if (lifetime.isZero() || lifetime.isNegative()) {
                throw new IllegalArgumentException(
                    "transfer session must expire after issue"
                );
            }
        }

        @Override
        public String toString() {
            return "TransferSession[sessionCredential=<redacted>, "
                + "issuerInstanceHandle="
                + issuerInstanceHandle
                + ", nodeId="
                + nodeId
                + ", attemptHandle="
                + attemptHandle
                + ", sourceHandle="
                + sourceHandle
                + ", leaseEpoch="
                + leaseEpoch
                + ", fencingTokenDigest="
                + fencingTokenDigest
                + ", sourceBindingDigest="
                + sourceBindingDigest
                + ", sourceSizeBytes="
                + sourceSizeBytes
                + ", sourceSha256="
                + sourceSha256
                + ", maxRangeBytes="
                + maxRangeBytes
                + ", nextOffset="
                + nextOffset
                + ", issuedAt="
                + issuedAt
                + ", expiresAt="
                + expiresAt
                + "]";
        }
    }

    public record RangeRequest(
        String sessionCredential,
        String issuerInstanceHandle,
        String attemptCredential,
        String nodeId,
        String attemptHandle,
        long leaseEpoch,
        String fencingTokenDigest,
        long offset,
        int length
    ) {
        public RangeRequest {
            sessionCredential = requireCredential(
                sessionCredential,
                "bimsession_",
                "sessionCredential"
            );
            issuerInstanceHandle = requireHandle(
                issuerInstanceHandle,
                "biminstance_",
                "issuerInstanceHandle"
            );
            attemptCredential = requireCredential(
                attemptCredential,
                "bimcred_",
                "attemptCredential"
            );
            nodeId = requireHandle(nodeId, "bimnode_", "nodeId");
            attemptHandle = requireHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            leaseEpoch = requireLeaseEpoch(leaseEpoch);
            fencingTokenDigest = requireDigest(
                fencingTokenDigest,
                "fencingTokenDigest"
            );
            if (offset < 0L) {
                throw new IllegalArgumentException(
                    "offset must be non-negative"
                );
            }
            if (length < 1 || length > MAX_RANGE_BYTES) {
                throw new IllegalArgumentException(
                    "length must be between one byte and 64 MiB"
                );
            }
        }

        @Override
        public String toString() {
            return "RangeRequest[sessionCredential=<redacted>, "
                + "issuerInstanceHandle="
                + issuerInstanceHandle
                + ", attemptCredential=<redacted>, nodeId="
                + nodeId
                + ", attemptHandle="
                + attemptHandle
                + ", leaseEpoch="
                + leaseEpoch
                + ", fencingTokenDigest="
                + fencingTokenDigest
                + ", offset="
                + offset
                + ", length="
                + length
                + "]";
        }
    }

    private static String requireCredential(
        String value,
        String prefix,
        String field
    ) {
        if (value == null
            || !value.startsWith(prefix)
            || !SHA_256.matcher(value.substring(prefix.length())).matches()) {
            throw new IllegalArgumentException(
                field + " must be an opaque 256-bit credential"
            );
        }
        return value;
    }

    private static String requireHandle(
        String value,
        String prefix,
        String field
    ) {
        if (value == null
            || !value.startsWith(prefix)
            || !SHA_256.matcher(value.substring(prefix.length())).matches()) {
            throw new IllegalArgumentException(
                field + " must be an opaque " + prefix + " handle"
            );
        }
        return value;
    }

    private static String requireDigest(String value, String field) {
        if (value == null || !SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                field + " must be a lowercase SHA-256 digest"
            );
        }
        return value;
    }

    private static long requireLeaseEpoch(long value) {
        if (value <= 0L) {
            throw new IllegalArgumentException(
                "leaseEpoch must be positive"
            );
        }
        return value;
    }

}
