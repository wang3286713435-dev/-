package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.util.Locale;
import java.util.Objects;

public final class BimLwV2LegacyIfcMimeRepairPolicy {

    public static final String LEGACY_MIME = "application/octet-stream";
    public static final String IFC_MIME = "application/ifc";

    private BimLwV2LegacyIfcMimeRepairPolicy() {
    }

    public static Decision decide(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!"MODEL".equals(normalize(snapshot.fileKind()))) {
            throw rejected("file business type is not MODEL");
        }
        if (!normalizeName(snapshot.fileName()).endsWith(".ifc")) {
            throw rejected("file name is not an IFC file");
        }
        if (!snapshot.hasExactBinding()) {
            throw rejected("canonical project/model/file/revision binding drifted");
        }
        if (!"PENDING".equals(normalize(snapshot.jobStatus()))) {
            throw rejected("job is no longer PENDING");
        }
        if (!snapshot.metadataExact()) {
            throw rejected("source checksum or size binding drifted");
        }
        if (snapshot.attemptCount() != 0) {
            throw rejected("job already has an attempt");
        }
        if (snapshot.artifactCount() != 0) {
            throw rejected("job already has an artifact");
        }
        if (snapshot.readyCount() != 0) {
            throw rejected("job already has a READY pointer");
        }
        if (snapshot.admissionCount() != 0) {
            throw rejected("job already has a rollout admission");
        }
        if (snapshot.physicalReferenceCount() != 1) {
            throw rejected("physical object is shared or no longer uniquely bound");
        }

        boolean allLegacy = snapshot.allMime(LEGACY_MIME);
        boolean allIfc = snapshot.allMime(IFC_MIME);
        if (!allLegacy && !allIfc) {
            throw rejected("source MIME metadata is partially normalized or inconsistent");
        }
        return allIfc ? Decision.ALREADY_REPAIRED : Decision.REPAIR;
    }

    private static IllegalStateException rejected(String reason) {
        return new IllegalStateException("BIM-LW legacy IFC MIME repair rejected: " + reason);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeName(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeMime(String value) {
        if (value == null) return "";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        int parameter = normalized.indexOf(';');
        return parameter < 0 ? normalized : normalized.substring(0, parameter).trim();
    }

    public enum Decision {
        REPAIR,
        ALREADY_REPAIRED
    }

    public record Snapshot(
        long expectedJobId,
        long expectedProjectId,
        long expectedModelId,
        long expectedFileId,
        long expectedRevisionId,
        long expectedRevisionObjectId,
        long expectedObjectVersionId,
        long actualProjectId,
        long actualModelId,
        long actualFileId,
        long actualRevisionId,
        long actualRevisionObjectId,
        long actualObjectVersionId,
        String jobStatus,
        String fileKind,
        String fileName,
        String jobChecksum,
        long jobSize,
        String revisionChecksum,
        long revisionSize,
        String objectVersionChecksum,
        long objectVersionSize,
        String storageObjectChecksum,
        long storageObjectSize,
        String jobMime,
        String fileMime,
        String revisionMime,
        String objectVersionMime,
        String storageObjectMime,
        int attemptCount,
        int artifactCount,
        int readyCount,
        int admissionCount,
        int physicalReferenceCount
    ) {
        boolean hasExactBinding() {
            return expectedJobId > 0
                && expectedProjectId == actualProjectId
                && expectedModelId == actualModelId
                && expectedFileId == actualFileId
                && expectedRevisionId == actualRevisionId
                && expectedRevisionObjectId == actualRevisionObjectId
                && expectedObjectVersionId == actualObjectVersionId;
        }

        boolean metadataExact() {
            String checksum = normalizeChecksum(jobChecksum);
            return checksum != null
                && checksum.equals(normalizeChecksum(revisionChecksum))
                && checksum.equals(normalizeChecksum(objectVersionChecksum))
                && checksum.equals(normalizeChecksum(storageObjectChecksum))
                && jobSize > 0
                && jobSize == revisionSize
                && jobSize == objectVersionSize
                && jobSize == storageObjectSize;
        }

        boolean allMime(String expected) {
            String normalized = normalizeMime(expected);
            return normalized.equals(normalizeMime(jobMime))
                && normalized.equals(normalizeMime(fileMime))
                && normalized.equals(normalizeMime(revisionMime))
                && normalized.equals(normalizeMime(objectVersionMime))
                && normalized.equals(normalizeMime(storageObjectMime));
        }

        Snapshot withMime(String mime) {
            return copy(fileKind, fileName, actualRevisionId, mime, mime, mime, mime, mime,
                attemptCount, artifactCount, readyCount, admissionCount,
                physicalReferenceCount);
        }

        Snapshot withRevisionMime(String mime) {
            return copy(fileKind, fileName, actualRevisionId, jobMime, fileMime, mime,
                objectVersionMime, storageObjectMime, attemptCount, artifactCount,
                readyCount, admissionCount, physicalReferenceCount);
        }

        Snapshot withName(String name) {
            return copy(fileKind, name, actualRevisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, attemptCount, artifactCount,
                readyCount, admissionCount, physicalReferenceCount);
        }

        Snapshot withFileKind(String kind) {
            return copy(kind, fileName, actualRevisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, attemptCount, artifactCount,
                readyCount, admissionCount, physicalReferenceCount);
        }

        Snapshot withActualRevisionId(long revisionId) {
            return copy(fileKind, fileName, revisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, attemptCount, artifactCount,
                readyCount, admissionCount, physicalReferenceCount);
        }

        Snapshot withAttemptCount(int count) {
            return copy(fileKind, fileName, actualRevisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, count, artifactCount, readyCount,
                admissionCount, physicalReferenceCount);
        }

        Snapshot withArtifactCount(int count) {
            return copy(fileKind, fileName, actualRevisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, attemptCount, count, readyCount,
                admissionCount, physicalReferenceCount);
        }

        Snapshot withReadyCount(int count) {
            return copy(fileKind, fileName, actualRevisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, attemptCount, artifactCount, count,
                admissionCount, physicalReferenceCount);
        }

        Snapshot withAdmissionCount(int count) {
            return copy(fileKind, fileName, actualRevisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, attemptCount, artifactCount,
                readyCount, count, physicalReferenceCount);
        }

        Snapshot withPhysicalReferenceCount(int count) {
            return copy(fileKind, fileName, actualRevisionId, jobMime, fileMime, revisionMime,
                objectVersionMime, storageObjectMime, attemptCount, artifactCount,
                readyCount, admissionCount, count);
        }

        private Snapshot copy(
            String kind,
            String name,
            long revisionId,
            String newJobMime,
            String newFileMime,
            String newRevisionMime,
            String newObjectVersionMime,
            String newStorageObjectMime,
            int attempts,
            int artifacts,
            int ready,
            int admissions,
            int references
        ) {
            return new Snapshot(
                expectedJobId, expectedProjectId, expectedModelId, expectedFileId,
                expectedRevisionId, expectedRevisionObjectId, expectedObjectVersionId,
                actualProjectId, actualModelId, actualFileId, revisionId,
                actualRevisionObjectId, actualObjectVersionId, jobStatus, kind, name,
                jobChecksum, jobSize, revisionChecksum, revisionSize,
                objectVersionChecksum, objectVersionSize, storageObjectChecksum,
                storageObjectSize, newJobMime, newFileMime, newRevisionMime,
                newObjectVersionMime, newStorageObjectMime, attempts, artifacts,
                ready, admissions, references
            );
        }

        private static String normalizeChecksum(String value) {
            return value == null || value.isBlank()
                ? null
                : value.trim().toLowerCase(Locale.ROOT);
        }
    }
}
