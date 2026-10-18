package com.zhuoyu.delivery.datasteward.storage;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;

final class StorageObjectificationRuntimePolicy {

    private static final Set<String> MODEL_EXTENSIONS = Set.of(
        "ifc", "rvt", "glb", "gltf", "obj", "fbx", "stl"
    );
    private static final Set<String> PREVIEW_EXTENSIONS = Set.of("dwg", "pdf");

    String effectiveStatus(
        String configuredStatus,
        boolean databaseReady,
        boolean objectStoreReady,
        boolean nasMounted,
        boolean capacitySafe,
        boolean degraded
    ) {
        String configured = configuredStatus == null
            ? "STOPPED"
            : configuredStatus.trim().toUpperCase(Locale.ROOT);
        if (!databaseReady || !objectStoreReady || !nasMounted || !capacitySafe) {
            return "BLOCKED";
        }
        if ("STOPPED".equals(configured) || "PAUSED".equals(configured)) {
            return configured;
        }
        return degraded ? "DEGRADED" : "RUNNING";
    }

    int candidatePriority(boolean recentlyRequested, String extension, Instant updatedAt, Instant now) {
        if (recentlyRequested) {
            return 1;
        }
        String normalizedExtension = extension == null
            ? ""
            : extension.trim().toLowerCase(Locale.ROOT);
        if (MODEL_EXTENSIONS.contains(normalizedExtension)) {
            return 2;
        }
        if (PREVIEW_EXTENSIONS.contains(normalizedExtension)) {
            return 3;
        }
        Instant reference = now == null ? Instant.now() : now;
        if (updatedAt != null && !updatedAt.isBefore(reference.minus(Duration.ofDays(7)))) {
            return 4;
        }
        return 5;
    }

    String projectStatus(
        String activeJobStatus,
        boolean circuitOpen,
        long eligibleCandidateFiles,
        long nasOnlyFiles,
        long failurePoolFiles,
        long governanceItems
    ) {
        String activeStatus = normalize(activeJobStatus);
        if (!activeStatus.isBlank()) {
            return "PAUSED".equals(activeStatus) ? "PAUSED" : "PROCESSING";
        }
        if (circuitOpen) {
            return "CIRCUIT_OPEN";
        }
        // Candidate eligibility is already proven file by file using a complete,
        // stable and readable scan. A stale sibling mapping must not block it.
        if (eligibleCandidateFiles > 0) {
            return "READY";
        }
        if (nasOnlyFiles == 0 && failurePoolFiles == 0) {
            return "COMPLETED";
        }
        if (governanceItems > 0) {
            return "GOVERNANCE_REQUIRED";
        }
        return "WAITING_FOR_SCAN";
    }

    Long estimatedRemainingSeconds(long remainingBytes, long averageBytesPerSecond) {
        if (remainingBytes <= 0) {
            return 0L;
        }
        if (averageBytesPerSecond <= 0) {
            return null;
        }
        return Math.max(1L, (long) Math.ceil(remainingBytes / (double) averageBytesPerSecond));
    }

    String recommendedAction(String outcomeCode, String failureCategory) {
        String outcome = normalize(outcomeCode);
        String failure = normalize(failureCategory);
        if ("OBJECT_STORE_NOT_READY".equals(outcome)) {
            return "检查 NAS 侧 MinIO 的网络、凭据和写入状态，恢复后再继续。";
        }
        if ("NAS_MOUNT_UNAVAILABLE".equals(outcome)) {
            return "重新挂载 NAS 并完成一次递归巡检，平台会在证据稳定后继续。";
        }
        if ("CAPACITY_LOW".equals(outcome)) {
            return "释放 NAS 存储空间或提高容量后再恢复自动对象化。";
        }
        if ("INTEGRITY_CHECK".equals(failure)) {
            return "重新校验源文件与对象副本的大小和 checksum，再决定重试。";
        }
        if ("SOURCE_UNREADABLE".equals(failure)) {
            return "先在台账治理中确认文件的新位置或恢复源文件可读性。";
        }
        if ("OBJECT_STORE_TEMPORARY".equals(failure)) {
            return "对象存储已恢复时可重试失败池；健康项目会继续推进。";
        }
        if ("NO_EXECUTABLE_CANDIDATE".equals(outcome)) {
            return "等待下一次 NAS 巡检；治理项和失败项不会被自动绕过。";
        }
        return "查看最近错误和失败池；无需停止其他健康项目。";
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }
}
