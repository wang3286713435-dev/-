package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** Forward-compatible, non-disclosing error contract for worker calls. */
public final class BimWorkerErrorContracts {

    private static final Pattern RAW_CODE = Pattern.compile(
        "[A-Z][A-Z0-9_]{0,95}"
    );
    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");

    private BimWorkerErrorContracts() {
    }

    public enum RequiredAction {
        NONE,
        RE_REGISTER,
        RENEW_CERTIFICATE,
        UPGRADE_AGENT,
        RECLAIM_ATTEMPT,
        RESTART_TRANSFER,
        STOP_ATTEMPT,
        DRAIN_NODE
    }

    public record ErrorEnvelope(
        BimWorkerProtocolV1.Metadata metadata,
        String rawCode,
        String message,
        boolean retryable,
        Long retryAfterSeconds,
        String traceId,
        RequiredAction requiredAction,
        Instant serverTime
    ) {
        public ErrorEnvelope {
            metadata = Objects.requireNonNull(metadata, "metadata");
            if (rawCode == null || !RAW_CODE.matcher(rawCode).matches()) {
                throw new IllegalArgumentException(
                    "rawCode must be a stable uppercase protocol code"
                );
            }
            message = requireSafeText(message, "message", 512);
            if (retryAfterSeconds != null && retryAfterSeconds <= 0L) {
                throw new IllegalArgumentException(
                    "retryAfterSeconds must be positive when present"
                );
            }
            if (!retryable && retryAfterSeconds != null) {
                throw new IllegalArgumentException(
                    "a non-retryable error cannot carry retryAfterSeconds"
                );
            }
            if (traceId == null || !TRACE_ID.matcher(traceId).matches()) {
                throw new IllegalArgumentException(
                    "traceId must be a server-issued 32-character hex value"
                );
            }
            requiredAction = Objects.requireNonNull(
                requiredAction,
                "requiredAction"
            );
            serverTime = Objects.requireNonNull(serverTime, "serverTime");
        }

        public Optional<BimWorkerErrorCode> knownCode() {
            return Arrays.stream(BimWorkerErrorCode.values())
                .filter(value -> value.name().equals(rawCode))
                .findFirst();
        }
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
