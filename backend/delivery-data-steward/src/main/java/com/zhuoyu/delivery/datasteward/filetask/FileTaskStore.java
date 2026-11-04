package com.zhuoyu.delivery.datasteward.filetask;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

public interface FileTaskStore {

    Duration ZIP_RETENTION = Duration.ofHours(24);

    enum TaskType {
        DIRECTORY_COPY,
        ZIP,
        BATCH,
        OFFICE_PREVIEW
    }

    enum ResourceType {
        FILE,
        DIRECTORY
    }

    enum TaskState {
        PENDING,
        RUNNING,
        SUCCEEDED,
        FAILED,
        CANCELLED,
        EXPIRED
    }

    enum ItemState {
        PENDING,
        RUNNING,
        SUCCEEDED,
        FAILED,
        CANCELLED
    }

    TaskSnapshot createOrFind(CreateTask task);

    Optional<TaskSnapshot> find(long projectId, UUID taskUuid);

    List<TaskItemSnapshot> items(long projectId, UUID taskUuid);

    record TaskItemSnapshot(
        long databaseId,
        long projectId,
        long taskDatabaseId,
        int ordinal,
        ResourceType resourceType,
        Long sourceFileId,
        Long sourceDirectoryId,
        Long sourceRevisionId,
        String sourceChecksum,
        Long sourceSizeBytes,
        String relativePath,
        String targetRelativePath,
        long expectedRowVersion,
        ItemState state,
        String errorCode,
        String errorMessage,
        Long resultFileId,
        Long resultDirectoryId,
        Long resultRevisionId,
        Long resultStorageObjectId,
        Long resultObjectVersionId,
        long rowVersion,
        Instant startedAt,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt
    ) {
        public TaskItemSnapshot(
            long databaseId, long projectId, long taskDatabaseId, int ordinal,
            ResourceType resourceType, Long sourceFileId, Long sourceDirectoryId,
            Long sourceRevisionId, String sourceChecksum, Long sourceSizeBytes,
            String relativePath, long expectedRowVersion, ItemState state,
            String errorCode, String errorMessage, Long resultFileId,
            Long resultDirectoryId, Long resultRevisionId, Long resultStorageObjectId,
            Long resultObjectVersionId, long rowVersion, Instant startedAt,
            Instant completedAt, Instant createdAt, Instant updatedAt
        ) {
            this(
                databaseId, projectId, taskDatabaseId, ordinal, resourceType,
                sourceFileId, sourceDirectoryId, sourceRevisionId, sourceChecksum,
                sourceSizeBytes, relativePath, null, expectedRowVersion, state,
                errorCode, errorMessage, resultFileId, resultDirectoryId,
                resultRevisionId, resultStorageObjectId, resultObjectVersionId,
                rowVersion, startedAt, completedAt, createdAt, updatedAt
            );
        }
    }

    Optional<TaskLease> claimNext(
        TaskType taskType,
        String leaseOwner,
        String leaseToken,
        Instant now,
        Instant leaseExpiresAt
    );

    TaskLease heartbeat(TaskLease lease, Instant now, Instant leaseExpiresAt);

    void succeed(TaskLease lease, TaskResult result, Instant now);

    void fail(TaskLease lease, String errorCode, String errorMessage, Instant now);

    void succeedItem(TaskLease lease, int ordinal, ItemResult result, Instant now);

    void recordAppliedEffect(TaskLease lease, int ordinal, ItemResult result, Instant now);

    void startItem(TaskLease lease, int ordinal, Instant now);

    void failItem(
        TaskLease lease,
        int ordinal,
        String errorCode,
        String errorMessage,
        Instant now
    );

    void updateProgress(TaskLease lease, long progressCurrent, long progressTotal, Instant now);

    void cancel(long projectId, UUID taskUuid, long expectedRowVersion, Instant now);

    int recoverStaleLeases(Instant now, int limit);

    int expireDueTasks(Instant now, int limit);

    record ItemResult(
        Long fileId,
        Long directoryId,
        Long revisionId,
        Long storageObjectId,
        Long objectVersionId
    ) {

        public ItemResult {
            requireOptionalPositive(fileId, "fileId");
            requireOptionalPositive(directoryId, "directoryId");
            requireOptionalPositive(revisionId, "revisionId");
            requireOptionalPositive(storageObjectId, "storageObjectId");
            requireOptionalPositive(objectVersionId, "objectVersionId");
            if (fileId != null && directoryId != null) {
                throw new IllegalArgumentException("an item result cannot be both a file and directory");
            }
            if ((revisionId != null || objectVersionId != null) && fileId == null) {
                throw new IllegalArgumentException("revision and object version results require fileId");
            }
        }
    }

    record TaskResult(Long storageObjectId, Long objectVersionId) {

        public TaskResult {
            if (storageObjectId != null && storageObjectId <= 0L) {
                throw new IllegalArgumentException("storageObjectId must be positive");
            }
            if (objectVersionId != null && objectVersionId <= 0L) {
                throw new IllegalArgumentException("objectVersionId must be positive");
            }
            if (objectVersionId != null && storageObjectId == null) {
                throw new IllegalArgumentException("objectVersionId requires storageObjectId");
            }
        }
    }

    record TaskLease(
        long databaseId,
        UUID taskUuid,
        long projectId,
        TaskType taskType,
        String leaseOwner,
        long leaseEpoch,
        String leaseToken,
        long rowVersion,
        Instant leaseExpiresAt
    ) {
    }

    record TaskSnapshot(
        long databaseId,
        UUID taskUuid,
        long projectId,
        TaskType taskType,
        String idempotencyKey,
        String requestHash,
        long requestedBy,
        TaskState state,
        long progressCurrent,
        long progressTotal,
        long rowVersion,
        String leaseOwner,
        long leaseEpoch,
        String leaseToken,
        Instant leaseExpiresAt,
        Instant lastHeartbeatAt,
        Long resultStorageObjectId,
        Long resultObjectVersionId,
        String failureCode,
        String failureMessage,
        Instant expiresAt,
        Instant requestedAt,
        Instant startedAt,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt,
        String actionCode,
        Long targetDirectoryId,
        String targetName,
        Long expectedTargetRowVersion
    ) {

        public TaskSnapshot(
            long databaseId, UUID taskUuid, long projectId, TaskType taskType,
            String idempotencyKey, String requestHash, long requestedBy,
            TaskState state, long progressCurrent, long progressTotal, long rowVersion,
            String leaseOwner, long leaseEpoch, String leaseToken, Instant leaseExpiresAt,
            Instant lastHeartbeatAt, Long resultStorageObjectId,
            Long resultObjectVersionId, String failureCode, String failureMessage,
            Instant expiresAt, Instant requestedAt, Instant startedAt,
            Instant completedAt, Instant createdAt, Instant updatedAt
        ) {
            this(
                databaseId, taskUuid, projectId, taskType, idempotencyKey, requestHash,
                requestedBy, state, progressCurrent, progressTotal, rowVersion,
                leaseOwner, leaseEpoch, leaseToken, leaseExpiresAt, lastHeartbeatAt,
                resultStorageObjectId, resultObjectVersionId, failureCode, failureMessage,
                expiresAt, requestedAt, startedAt, completedAt, createdAt, updatedAt,
                null, null, null, null
            );
        }
    }

    record CreateTask(
        UUID taskUuid,
        long projectId,
        TaskType taskType,
        String idempotencyKey,
        String requestHash,
        long requestedBy,
        Instant requestedAt,
        Instant expiresAt,
        List<TaskItemInput> items,
        String actionCode,
        Long targetDirectoryId,
        String targetName,
        Long expectedTargetRowVersion
    ) {

        public CreateTask(
            UUID taskUuid, long projectId, TaskType taskType, String idempotencyKey,
            String requestHash, long requestedBy, Instant requestedAt,
            Instant expiresAt, List<TaskItemInput> items
        ) {
            this(
                taskUuid, projectId, taskType, idempotencyKey, requestHash,
                requestedBy, requestedAt, expiresAt, items,
                taskType == TaskType.DIRECTORY_COPY ? "COPY"
                    : taskType == TaskType.BATCH ? "TRASH" : null,
                taskType == TaskType.DIRECTORY_COPY ? 1L : null,
                taskType == TaskType.DIRECTORY_COPY ? "copy" : null,
                taskType == TaskType.DIRECTORY_COPY ? 0L : null
            );
        }

        public CreateTask {
            Objects.requireNonNull(taskUuid, "taskUuid");
            Objects.requireNonNull(taskType, "taskType");
            requirePositive(projectId, "projectId");
            requireText(idempotencyKey, 128, "idempotencyKey");
            requireDigest(requestHash, "requestHash");
            requirePositive(requestedBy, "requestedBy");
            Objects.requireNonNull(requestedAt, "requestedAt");
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (items.isEmpty()) {
                throw new IllegalArgumentException("items must not be empty");
            }
            if (taskType == TaskType.ZIP) {
                if (!requestedAt.plus(ZIP_RETENTION).equals(expiresAt)) {
                    throw new IllegalArgumentException("ZIP tasks must expire in exactly 24 hours");
                }
            } else if (expiresAt != null) {
                throw new IllegalArgumentException(taskType + " tasks must not set expiresAt");
            }
            validateTarget(taskType, actionCode, targetDirectoryId, targetName,
                expectedTargetRowVersion);
            var ordinals = new HashSet<Integer>();
            for (TaskItemInput item : items) {
                if (!ordinals.add(item.ordinal())) {
                    throw new IllegalArgumentException("item ordinals must be unique");
                }
            }
        }

        private static void validateTarget(
            TaskType taskType,
            String actionCode,
            Long targetDirectoryId,
            String targetName,
            Long expectedTargetRowVersion
        ) {
            if (taskType == TaskType.ZIP || taskType == TaskType.OFFICE_PREVIEW) {
                if (actionCode != null || targetDirectoryId != null || targetName != null
                    || expectedTargetRowVersion != null) {
                    throw new IllegalArgumentException("ZIP tasks cannot define a target");
                }
                return;
            }
            String normalizedAction = actionCode == null ? null : actionCode.trim().toUpperCase();
            if (taskType == TaskType.DIRECTORY_COPY) {
                if (!"COPY".equals(normalizedAction)) {
                    throw new IllegalArgumentException("directory copy action must be COPY");
                }
                requirePositive(targetDirectoryId, "targetDirectoryId");
                requireText(targetName, 255, "targetName");
                requireNonNegative(expectedTargetRowVersion, "expectedTargetRowVersion");
                return;
            }
            if (!List.of("MOVE", "COPY", "TRASH").contains(normalizedAction)) {
                throw new IllegalArgumentException("batch action must be MOVE, COPY or TRASH");
            }
            if ("TRASH".equals(normalizedAction)) {
                if (targetDirectoryId != null || targetName != null
                    || expectedTargetRowVersion != null) {
                    throw new IllegalArgumentException("trash batch cannot define a target");
                }
            } else {
                requirePositive(targetDirectoryId, "targetDirectoryId");
                requireNonNegative(expectedTargetRowVersion, "expectedTargetRowVersion");
            }
        }
    }

    record TaskItemInput(
        int ordinal,
        ResourceType resourceType,
        Long sourceFileId,
        Long sourceDirectoryId,
        Long sourceRevisionId,
        String sourceChecksum,
        Long sourceSizeBytes,
        String relativePath,
        String targetRelativePath,
        long expectedRowVersion
    ) {

        private static final Pattern UNSAFE_PATH = Pattern.compile(
            "(^[/\\\\])|(^|[/\\\\])\\.\\.([/\\\\]|$)"
        );

        public TaskItemInput {
            if (ordinal <= 0) {
                throw new IllegalArgumentException("ordinal must be positive");
            }
            Objects.requireNonNull(resourceType, "resourceType");
            requireText(relativePath, 1024, "relativePath");
            if (UNSAFE_PATH.matcher(relativePath).find()) {
                throw new IllegalArgumentException("relativePath must remain relative");
            }
            if (targetRelativePath != null) {
                requireText(targetRelativePath, 1024, "targetRelativePath");
                if (UNSAFE_PATH.matcher(targetRelativePath).find()) {
                    throw new IllegalArgumentException("targetRelativePath must remain relative");
                }
            }
            if (expectedRowVersion < 0L) {
                throw new IllegalArgumentException("expectedRowVersion must not be negative");
            }
            if (resourceType == ResourceType.FILE) {
                requirePositive(sourceFileId, "sourceFileId");
                requirePositive(sourceRevisionId, "sourceRevisionId");
                requireDigest(sourceChecksum, "sourceChecksum");
                if (sourceSizeBytes == null || sourceSizeBytes < 0L) {
                    throw new IllegalArgumentException("sourceSizeBytes must not be negative");
                }
                if (sourceDirectoryId != null) {
                    throw new IllegalArgumentException("FILE items cannot reference a source directory");
                }
            } else {
                requirePositive(sourceDirectoryId, "sourceDirectoryId");
                if (sourceFileId != null || sourceRevisionId != null
                    || sourceChecksum != null || sourceSizeBytes != null) {
                    throw new IllegalArgumentException("DIRECTORY items cannot reference file content");
                }
            }
        }

        public TaskItemInput(
            int ordinal, ResourceType resourceType, Long sourceFileId,
            Long sourceDirectoryId, Long sourceRevisionId, String sourceChecksum,
            Long sourceSizeBytes, String relativePath, long expectedRowVersion
        ) {
            this(
                ordinal, resourceType, sourceFileId, sourceDirectoryId,
                sourceRevisionId, sourceChecksum, sourceSizeBytes, relativePath,
                null, expectedRowVersion
            );
        }
    }

    private static void requireDigest(String value, String field) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(field + " must be a lowercase SHA-256 digest");
        }
    }

    private static void requirePositive(Long value, String field) {
        if (value == null || value <= 0L) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }

    private static void requireText(String value, int maxLength, String field) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(field + " must contain 1-" + maxLength + " characters");
        }
    }

    private static void requireOptionalPositive(Long value, String field) {
        if (value != null && value <= 0L) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }

    private static void requireNonNegative(Long value, String field) {
        if (value == null || value < 0L) {
            throw new IllegalArgumentException(field + " must not be negative");
        }
    }
}
