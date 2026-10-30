package com.zhuoyu.delivery.datasteward.storage;

import java.time.Instant;
import java.util.Locale;

final class StorageObjectificationQueuePolicy {

    private static final long[] RETRY_DELAYS_SECONDS = {15L, 60L, 300L};

    FailureDecision classify(String failureCode) {
        String code = failureCode == null ? "" : failureCode.trim().toUpperCase(Locale.ROOT);
        return switch (code) {
            case "STORAGE_MIGRATION_UPLOAD_FAILED", "OBJECT_UPLOAD_FAILED",
                 "STORAGE_OBJECT_UNAVAILABLE", "STORAGE_CONNECTION_TIMEOUT" ->
                new FailureDecision("OBJECT_STORE_TEMPORARY", "AUTO_RETRY");
            case "STORAGE_MIGRATION_VERIFY_FAILED", "STORAGE_MIGRATION_CHECKSUM_FAILED",
                 "OBJECT_UPLOAD_VERIFY_FAILED" ->
                new FailureDecision("INTEGRITY_CHECK", "AUTO_RETRY");
            case "STORAGE_CONTENT_SCANNER_UNAVAILABLE", "STORAGE_CONTENT_VERIFICATION_UNAVAILABLE" ->
                new FailureDecision("CONTENT_SCANNER_TEMPORARY", "AUTO_RETRY");
            case "STORAGE_SOURCE_SNAPSHOT_CHANGED", "STORAGE_SOURCE_NOT_STABLE",
                 "STORAGE_SOURCE_NOT_READY", "STORAGE_CONTENT_SOURCE_CHANGED",
                 "STORAGE_CONTENT_SOURCE_NOT_READY" ->
                new FailureDecision("SOURCE_CHANGED", "WAIT_SOURCE_STABILITY");
            case "ASSET_FILE_NOT_READABLE", "SOURCE_MISSING", "SOURCE_UNREADABLE" ->
                new FailureDecision("SOURCE_UNREADABLE", "GOVERNANCE_REQUIRED");
            case "STORAGE_OBJECT_MISSING", "STORAGE_OBJECT_NOT_READABLE",
                 "STORAGE_OBJECT_SIZE_MISMATCH", "STORAGE_OBJECT_CHECKSUM_MISMATCH",
                 "OBJECT_VERSION_REPAIR_REQUIRED" ->
                new FailureDecision("OBJECT_INTEGRITY", "OBJECT_REPAIR_REQUIRED");
            case "STORAGE_MIGRATION_FILE_PROJECT_MISMATCH", "PROJECT_ACCESS_DENIED",
                 "FILE_ACCESS_FORBIDDEN" ->
                new FailureDecision("PERMISSION_DENIED", "GOVERNANCE_REQUIRED");
            case "STORAGE_MIGRATION_TARGET_PROVIDER_INVALID", "STORAGE_SOURCE_UNSUPPORTED" ->
                new FailureDecision("UNSUPPORTED_SOURCE", "GOVERNANCE_REQUIRED");
            case "STORAGE_MIGRATION_FILE_TOO_LARGE", "STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED" ->
                new FailureDecision("SAFETY_LIMIT", "GOVERNANCE_REQUIRED");
            case "STORAGE_CONTENT_SAFETY_REJECTED", "STORAGE_CONTENT_SCAN_INCOMPLETE" ->
                new FailureDecision("CONTENT_SAFETY", "GOVERNANCE_REQUIRED");
            case "STORAGE_MIGRATION_FILE_NOT_ACTIVE", "SOURCE_MISSING_CONFIRMED",
                 "SOURCE_RETIRED", "LEDGER_GOVERNANCE_REQUIRED" ->
                new FailureDecision("LEDGER_GOVERNANCE", "GOVERNANCE_REQUIRED");
            case "PROJECT_OBJECTIFICATION_CIRCUIT_OPEN", "OBJECTIFICATION_CIRCUIT_OPEN" ->
                new FailureDecision("PROJECT_CIRCUIT", "PROJECT_CIRCUIT_OPEN");
            case "DATABASE_NOT_READY", "NAS_MOUNT_UNAVAILABLE", "MINIO_NOT_READY",
                 "CAPACITY_LOW", "OBJECTIFICATION_GLOBAL_PAUSED" ->
                new FailureDecision("GLOBAL_DEPENDENCY", "GLOBAL_PAUSED");
            case "", "UNCLASSIFIED", "UNSET", "QUEUE_ITEM_FAILED",
                 "STORAGE_MIGRATION_FAILED" ->
                new FailureDecision("UNCLASSIFIED", "RECLASSIFY_AND_RETRY");
            default -> new FailureDecision("UNKNOWN", "GOVERNANCE_REQUIRED");
        };
    }

    Instant nextRetryAt(Instant failedAt, int automaticRetryCount) {
        if (failedAt == null || automaticRetryCount <= 0 || automaticRetryCount > RETRY_DELAYS_SECONDS.length) {
            return null;
        }
        return failedAt.plusSeconds(RETRY_DELAYS_SECONDS[automaticRetryCount - 1]);
    }

    String terminalJobStatus(long terminalFailureCount, boolean continueOnFailure) {
        if (terminalFailureCount <= 0) {
            return "COMPLETED";
        }
        return continueOnFailure ? "COMPLETED_WITH_FAILURES" : "FAILED";
    }

    CircuitDecision evaluateCircuit(
        int continuationSequence,
        int consecutiveAllFailedBatches,
        long sameCategoryTerminalFailures
    ) {
        if (continuationSequence <= 0) {
            return new CircuitDecision(false, null);
        }
        if (consecutiveAllFailedBatches >= 3) {
            return new CircuitDecision(true, "CONSECUTIVE_ALL_FAILED_BATCHES");
        }
        if (sameCategoryTerminalFailures >= 20) {
            return new CircuitDecision(true, "SAME_CATEGORY_TERMINAL_FAILURES");
        }
        return new CircuitDecision(false, null);
    }

    boolean canManuallyRetry(String retryDisposition) {
        return "AUTO_RETRY".equals(retryDisposition)
            || "RECLASSIFY_AND_RETRY".equals(retryDisposition);
    }

    record FailureDecision(String failureCategory, String retryDisposition) {
    }

    record CircuitDecision(boolean open, String reason) {
    }
}
