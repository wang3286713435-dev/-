package com.zhuoyu.delivery.datasteward.filetask;

import com.zhuoyu.delivery.datasteward.change.ProjectChangeApplicationService;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ItemResult;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.ResourceType;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskItemSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskSnapshot;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskState;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore.TaskType;
import com.zhuoyu.delivery.datasteward.nas.application.ControlledNasApplicationService;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.NasOperationResponse;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository.FileRecord;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(
    prefix = "delivery.file-task",
    name = "worker-enabled",
    havingValue = "true",
    matchIfMissing = false
)
public class DataHubFileTaskExecutionAdapter implements
    DirectoryCopyTaskPort,
    BatchTaskItemPort,
    ZipTaskGenerationPort,
    FileTaskCleanupPort {

    private static final String ZIP_CONTENT_TYPE = "application/zip";
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final long HEARTBEAT_BYTES = 32L * 1024L * 1024L;

    private final FileTaskStore tasks;
    private final ControlledNasApplicationService nas;
    private final LogicalDirectoryRepository directories;
    private final ControlledNasRepository files;
    private final FileRevisionRepository revisions;
    private final RevisionContentAccessService revisionContent;
    private final StorageService storage;
    private final FileTaskZipObjectLedger zipLedger;
    private final ZipTaskArtifactStore zipArtifacts;
    private final ProjectChangeApplicationService changes;
    private final Clock clock;

    @Autowired
    public DataHubFileTaskExecutionAdapter(
        FileTaskStore tasks,
        ControlledNasApplicationService nas,
        LogicalDirectoryRepository directories,
        ControlledNasRepository files,
        FileRevisionRepository revisions,
        RevisionContentAccessService revisionContent,
        StorageService storage,
        FileTaskZipObjectLedger zipLedger,
        ZipTaskArtifactStore zipArtifacts,
        ProjectChangeApplicationService changes
    ) {
        this(
            tasks, nas, directories, files, revisions, revisionContent, storage,
            zipLedger, zipArtifacts, changes, Clock.systemUTC()
        );
    }

    DataHubFileTaskExecutionAdapter(
        FileTaskStore tasks,
        ControlledNasApplicationService nas,
        LogicalDirectoryRepository directories,
        ControlledNasRepository files,
        FileRevisionRepository revisions,
        RevisionContentAccessService revisionContent,
        StorageService storage,
        FileTaskZipObjectLedger zipLedger,
        ZipTaskArtifactStore zipArtifacts,
        ProjectChangeApplicationService changes,
        Clock clock
    ) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.nas = Objects.requireNonNull(nas, "nas");
        this.directories = Objects.requireNonNull(directories, "directories");
        this.files = Objects.requireNonNull(files, "files");
        this.revisions = Objects.requireNonNull(revisions, "revisions");
        this.revisionContent = Objects.requireNonNull(revisionContent, "revisionContent");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.zipLedger = Objects.requireNonNull(zipLedger, "zipLedger");
        this.zipArtifacts = Objects.requireNonNull(zipArtifacts, "zipArtifacts");
        this.changes = Objects.requireNonNull(changes, "changes");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    @Transactional
    public FileTaskItemOutcome copy(
        FileTaskExecutionControl control,
        TaskItemSnapshot item
    ) {
        try {
            ExecutionSnapshot snapshot = requireExecution(control, item, TaskType.DIRECTORY_COPY);
            requireAction(snapshot.task(), "COPY");
            ItemResult replay = appliedResult(item);
            if (replay != null) {
                return FileTaskItemOutcome.succeeded(replay);
            }
            LogicalDirectoryRecord target = requireTargetDirectory(snapshot.task());
            String sourceRoot = sourceRoot(snapshot.items());
            if (item.resourceType() == ResourceType.DIRECTORY) {
                requireDirectorySnapshot(item);
                LogicalDirectoryRecord result = ensureCopyDirectory(
                    snapshot.task(), target, sourceRoot, item.relativePath()
                );
                ItemResult applied = new ItemResult(null, result.id(), null, null, null);
                control.recordAppliedEffect(item.ordinal(), applied);
                recordChange(
                    snapshot.task(), item, "DIRECTORY", result.id(),
                    "directory.changed", "copy"
                );
                return FileTaskItemOutcome.succeeded(applied);
            }
            validateFixedFile(item, false, true);
            LogicalDirectoryRecord parent = ensureCopyParent(
                snapshot.task(), target, sourceRoot, item.relativePath()
            );
            String targetName = leafName(item.relativePath());
            NasOperationResponse operation = nas.copyFile(
                snapshot.task().requestedBy(),
                snapshot.task().projectId(),
                item.sourceFileId(),
                new ControlledNasDtos.FileCopyRequest(
                    parent.relativePath(), targetName,
                    itemIdempotencyKey(snapshot.task(), item), true
                )
            );
            ItemResult result = fileResult(
                snapshot.task().projectId(), operation.fileId()
            );
            control.recordAppliedEffect(item.ordinal(), result);
            recordChange(
                snapshot.task(), item, "FILE", result.fileId(),
                "file.updated", "copy"
            );
            return FileTaskItemOutcome.succeeded(result);
        } catch (FileTaskExecutionException failure) {
            return failed(failure);
        } catch (BusinessException failure) {
            return failed(failure);
        }
    }

    @Override
    @Transactional
    public FileTaskItemOutcome execute(
        FileTaskExecutionControl control,
        TaskItemSnapshot item
    ) {
        try {
            ExecutionSnapshot snapshot = requireExecution(control, item, TaskType.BATCH);
            String action = normalizedAction(snapshot.task().actionCode());
            if (!Set.of("MOVE", "COPY", "TRASH").contains(action)) {
                throw failure("FILE_TASK_ACTION_INVALID", "Batch task action is invalid.");
            }
            ItemResult replay = appliedResult(item);
            if (replay != null) {
                return FileTaskItemOutcome.succeeded(replay);
            }
            LogicalDirectoryRecord target = "TRASH".equals(action)
                ? null : requireTargetDirectory(snapshot.task());
            if (item.resourceType() == ResourceType.DIRECTORY) {
                return executeDirectoryBatch(control, snapshot.task(), item, target, action);
            }
            validateFixedFile(item, false, true);
            return executeFileBatch(control, snapshot, item, target, action);
        } catch (FileTaskExecutionException failure) {
            return failed(failure);
        } catch (BusinessException failure) {
            return failed(failure);
        }
    }

    @Override
    public ZipOutput generate(
        FileTaskExecutionControl control,
        List<TaskItemSnapshot> suppliedItems
    ) {
        Objects.requireNonNull(suppliedItems, "items");
        ExecutionSnapshot snapshot = requireExecution(
            control, suppliedItems, TaskType.ZIP
        );
        Path archive;
        try {
            archive = Files.createTempFile("delivery-file-task-", ".zip");
        } catch (IOException exception) {
            throw failure(
                "FILE_TASK_ZIP_TEMP_FAILED",
                "ZIP temporary file could not be created.", exception
            );
        }
        StorageService.ObjectWriteResult written = null;
        try {
            writeArchive(control, snapshot.items(), archive);
            long sizeBytes = Files.size(archive);
            String checksum = sha256(archive);
            try {
                control.heartbeat();
                written = storage.writeDerivedObject(
                    checksum, ZIP_CONTENT_TYPE, sizeBytes,
                    new HeartbeatInputStream(Files.newInputStream(archive), control),
                    null, "zip"
                );
                requireWrittenZip(written, checksum, sizeBytes);
                long storageObjectId = zipLedger.register(
                    control.fence(), snapshot.task().requestedBy(), written, clock.instant()
                );
                return new ZipOutput(
                    UUID.randomUUID(), storageObjectId, null, checksum, sizeBytes
                );
            } catch (RuntimeException exception) {
                if (written != null) {
                    storage.removeDerivedObject(written);
                }
                if (exception instanceof FileTaskExecutionException executionFailure) {
                    throw executionFailure;
                }
                if (exception instanceof BusinessException businessFailure) {
                    throw failure(
                        safeCode(businessFailure.getCode()),
                        safeMessage(businessFailure.getMessage()), businessFailure
                    );
                }
                throw failure(
                    "FILE_TASK_ZIP_LEDGER_FAILED",
                    "ZIP ledger registration failed.", exception
                );
            }
        } catch (IOException exception) {
            throw failure(
                "FILE_TASK_ZIP_WRITE_FAILED",
                "ZIP generation failed while writing fixed content.", exception
            );
        } finally {
            try {
                Files.deleteIfExists(archive);
            } catch (IOException ignored) {
                // The controlled object is already ledgered; local temp cleanup is best effort.
            }
        }
    }

    @Override
    public void onCleanupRequired(CleanupRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.fence().taskType() != TaskType.ZIP) {
            return;
        }
        Instant now = clock.instant();
        List<FileTaskZipObjectLedger.CleanupObject> objects;
        try {
            objects = zipLedger.claimCleanup(request.fence(), now);
        } catch (RuntimeException ignored) {
            return;
        }
        for (FileTaskZipObjectLedger.CleanupObject object : objects) {
            try {
                storage.removeDerivedObject(object.object());
                StorageService.ObjectProbeResult probe = storage.probeObject(
                    object.object().provider(), object.object().bucket(),
                    object.object().objectKey(), object.object().sizeBytes()
                );
                if (probe.missing()) {
                    zipLedger.markCleaned(object, now);
                }
            } catch (RuntimeException ignored) {
                // Keep CLEANUP_PENDING so a later callback can retry safely.
            }
        }
    }

    @Override
    public int cleanupExpired(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        Instant now = clock.instant();
        int cleaned = 0;
        for (ZipTaskArtifactStore.CleanupCandidate candidate
            : zipArtifacts.listExpiredCleanupCandidates(now, safeLimit)) {
            long artifactRowVersion = candidate.rowVersion();
            try {
                if ("READY".equals(candidate.state())) {
                    zipArtifacts.markCleanupPending(
                        candidate.projectId(), candidate.taskUuid(), candidate.artifactUuid(),
                        artifactRowVersion, now
                    );
                    artifactRowVersion++;
                }
                Optional<FileTaskZipObjectLedger.CleanupObject> claimed =
                    zipLedger.claimCleanup(candidate.storageObjectId(), now);
                if (claimed.isPresent()) {
                    FileTaskZipObjectLedger.CleanupObject object = claimed.get();
                    storage.removeDerivedObject(object.object());
                    StorageService.ObjectProbeResult probe = storage.probeObject(
                        object.object().provider(), object.object().bucket(),
                        object.object().objectKey(), object.object().sizeBytes()
                    );
                    if (!probe.missing()) {
                        continue;
                    }
                    zipLedger.markCleaned(object, now);
                } else if (!zipLedger.isCleaned(candidate.storageObjectId())) {
                    continue;
                }
                zipArtifacts.markCleaned(
                    candidate.projectId(), candidate.taskUuid(), candidate.artifactUuid(),
                    artifactRowVersion, now
                );
                cleaned++;
            } catch (RuntimeException ignored) {
                // Keep CLEANUP_PENDING so the next maintenance tick can retry safely.
            }
        }
        return cleaned;
    }

    private FileTaskItemOutcome executeDirectoryBatch(
        FileTaskExecutionControl control,
        TaskSnapshot task,
        TaskItemSnapshot item,
        LogicalDirectoryRecord target,
        String action
    ) {
        LogicalDirectoryRecord source = requireDirectorySnapshot(item);
        NasOperationResponse operation;
        if ("MOVE".equals(action)) {
            operation = nas.moveDirectory(
                task.requestedBy(), task.projectId(),
                new ControlledNasDtos.DirectoryMoveRequest(
                    source.relativePath(), target.relativePath(), true
                )
            );
        } else if ("TRASH".equals(action)) {
            operation = nas.quarantineDirectory(
                task.requestedBy(), task.projectId(),
                new ControlledNasDtos.DirectoryQuarantineRequest(
                    source.relativePath(), "file-task:" + task.taskUuid(), true
                )
            );
        } else if ("COPY".equals(action)) {
            LogicalDirectoryRecord copied = ensureBatchTargetDirectory(
                task, target, item.targetRelativePath()
            );
            ItemResult result = new ItemResult(null, copied.id(), null, null, null);
            control.recordAppliedEffect(item.ordinal(), result);
            recordChange(
                task, item, "DIRECTORY", copied.id(), "directory.changed", action
            );
            return FileTaskItemOutcome.succeeded(result);
        } else {
            throw failure("FILE_TASK_ACTION_INVALID", "Batch task action is invalid.");
        }
        Long resultId = operation.directoryId() == null
            ? source.id() : operation.directoryId();
        ItemResult result = new ItemResult(null, resultId, null, null, null);
        control.recordAppliedEffect(item.ordinal(), result);
        recordChange(
            task, item, "DIRECTORY", resultId, "directory.changed", action
        );
        return FileTaskItemOutcome.succeeded(result);
    }

    private FileTaskItemOutcome executeFileBatch(
        FileTaskExecutionControl control,
        ExecutionSnapshot snapshot,
        TaskItemSnapshot item,
        LogicalDirectoryRecord target,
        String action
    ) {
        TaskSnapshot task = snapshot.task();
        NasOperationResponse operation;
        if ("MOVE".equals(action)) {
            operation = nas.moveFile(
                task.requestedBy(), task.projectId(), item.sourceFileId(),
                new ControlledNasDtos.FileMoveRequest(target.relativePath(), true)
            );
        } else if ("COPY".equals(action)) {
            String targetPath = item.targetRelativePath();
            String targetName = targetPath == null
                ? batchTargetName(snapshot, item)
                : leafName(targetPath);
            LogicalDirectoryRecord copyTarget = targetPath == null
                ? target
                : ensureBatchTargetDirectory(
                    task, target, parentPath(targetPath)
                );
            operation = nas.copyFile(
                task.requestedBy(), task.projectId(), item.sourceFileId(),
                new ControlledNasDtos.FileCopyRequest(
                    copyTarget.relativePath(), targetName,
                    itemIdempotencyKey(task, item), true
                )
            );
        } else {
            operation = nas.quarantineFile(
                task.requestedBy(), task.projectId(), item.sourceFileId(),
                new ControlledNasDtos.FileQuarantineRequest(
                    "file-task:" + task.taskUuid(), true
                )
            );
        }
        Long resultId = operation.fileId() == null
            ? item.sourceFileId() : operation.fileId();
        ItemResult result = fileResult(task.projectId(), resultId);
        control.recordAppliedEffect(item.ordinal(), result);
        recordChange(
            task, item, "FILE", result.fileId(),
            "TRASH".equals(action) ? "file.removed" : "file.updated", action
        );
        return FileTaskItemOutcome.succeeded(result);
    }

    private LogicalDirectoryRecord ensureBatchTargetDirectory(
        TaskSnapshot task,
        LogicalDirectoryRecord target,
        String relativePath
    ) {
        String path = relativePath == null || relativePath.isBlank()
            ? "" : normalizePath(relativePath);
        if (path.isEmpty()) {
            return target;
        }
        LogicalDirectoryRecord parent = target;
        StringBuilder destination = new StringBuilder();
        for (String name : path.split("/")) {
            if (destination.length() > 0) {
                destination.append('/');
            }
            destination.append(name);
            ControlledNasDtos.LogicalDirectoryResponse created =
                nas.createLogicalDirectoryIdempotent(
                    task.requestedBy(), task.projectId(),
                    directoryIdempotencyKey(task, "batch:" + destination),
                    new ControlledNasDtos.LogicalDirectoryCreateRequest(
                        parent.id(), name, null, true
                    )
                );
            LogicalDirectoryRecord currentParent = parent;
            parent = directories.findById(task.projectId(), created.directoryId())
                .filter(LogicalDirectoryRecord::active)
                .filter(LogicalDirectoryRecord::logicalObjectDirectory)
                .orElseGet(() -> new LogicalDirectoryRecord(
                    created.directoryId(), task.projectId(), currentParent.id(),
                    joinPath(currentParent.relativePath(), name), name,
                    currentParent.relativePath(),
                    0, "LOGICAL_OBJECT", false, "ACTIVE", 0L
                ));
        }
        return parent;
    }

    private void recordChange(
        TaskSnapshot task,
        TaskItemSnapshot item,
        String resourceType,
        Long resourceId,
        String actionCode,
        String operation
    ) {
        changes.recordCommandChange(
            task.requestedBy(), task.projectId(), resourceType, resourceId, actionCode,
            "file-task:" + task.taskUuid() + ":"
                + task.taskType().name().toLowerCase(Locale.ROOT) + ":"
                + item.ordinal() + ":" + operation.toLowerCase(Locale.ROOT)
        );
    }

    private String batchTargetName(ExecutionSnapshot snapshot, TaskItemSnapshot item) {
        String targetName = snapshot.task().targetName();
        if (targetName == null || targetName.isBlank()) {
            return leafName(item.relativePath());
        }
        if (snapshot.items().size() != 1) {
            throw failure(
                "FILE_TASK_TARGET_NAME_AMBIGUOUS",
                "A batch target name can only be used with one item."
            );
        }
        return targetName.trim();
    }

    private LogicalDirectoryRecord ensureCopyParent(
        TaskSnapshot task,
        LogicalDirectoryRecord target,
        String sourceRoot,
        String itemPath
    ) {
        String relative = relativeToRoot(sourceRoot, itemPath);
        int separator = relative.lastIndexOf('/');
        String parent = separator < 0 ? "" : relative.substring(0, separator);
        return ensureCopyDirectory(task, target, "", parent);
    }

    private LogicalDirectoryRecord ensureCopyDirectory(
        TaskSnapshot task,
        LogicalDirectoryRecord target,
        String sourceRoot,
        String itemPath
    ) {
        String relative = sourceRoot.isEmpty()
            ? itemPath == null || itemPath.isBlank() ? "" : normalizePath(itemPath)
            : relativeToRoot(sourceRoot, itemPath);
        List<String> names = new ArrayList<>();
        names.add(task.targetName().trim());
        if (!relative.isEmpty()) {
            names.addAll(List.of(relative.split("/")));
        }
        LogicalDirectoryRecord parent = target;
        StringBuilder destination = new StringBuilder();
        for (String name : names) {
            if (destination.length() > 0) {
                destination.append('/');
            }
            destination.append(name);
            ControlledNasDtos.LogicalDirectoryResponse created =
                nas.createLogicalDirectoryIdempotent(
                    task.requestedBy(), task.projectId(),
                    directoryIdempotencyKey(task, destination.toString()),
                    new ControlledNasDtos.LogicalDirectoryCreateRequest(
                        parent.id(), name, null, true
                    )
                );
            LogicalDirectoryRecord currentParent = parent;
            parent = directories.findById(task.projectId(), created.directoryId())
                .filter(LogicalDirectoryRecord::active)
                .filter(LogicalDirectoryRecord::logicalObjectDirectory)
                .orElseGet(() -> new LogicalDirectoryRecord(
                    created.directoryId(), task.projectId(), currentParent.id(),
                    joinPath(currentParent.relativePath(), name), name,
                    currentParent.relativePath(),
                    0, "LOGICAL_OBJECT", false, "ACTIVE", 0L
                ));
        }
        return parent;
    }

    private ExecutionSnapshot requireExecution(
        FileTaskExecutionControl control,
        TaskItemSnapshot supplied,
        TaskType expectedType
    ) {
        ExecutionSnapshot snapshot = requireTask(control, expectedType);
        requireCurrentItem(snapshot, supplied);
        return snapshot;
    }

    private ExecutionSnapshot requireExecution(
        FileTaskExecutionControl control,
        List<TaskItemSnapshot> supplied,
        TaskType expectedType
    ) {
        ExecutionSnapshot snapshot = requireTask(control, expectedType);
        if (supplied.size() != snapshot.items().size()) {
            throw failure(
                "FILE_TASK_SNAPSHOT_CHANGED", "Task item snapshot count changed."
            );
        }
        for (TaskItemSnapshot item : supplied) {
            requireCurrentItem(snapshot, item);
        }
        Set<Integer> suppliedOrdinals = supplied.stream()
            .map(TaskItemSnapshot::ordinal).collect(java.util.stream.Collectors.toSet());
        if (suppliedOrdinals.size() != supplied.size()) {
            throw failure(
                "FILE_TASK_SNAPSHOT_CHANGED", "Task item snapshot contains duplicates."
            );
        }
        return snapshot;
    }

    private ExecutionSnapshot requireTask(
        FileTaskExecutionControl control,
        TaskType expectedType
    ) {
        Objects.requireNonNull(control, "control");
        control.throwIfCancellationRequested();
        FileTaskExecutionControl.Fence fence = Objects.requireNonNull(
            control.fence(), "control fence"
        );
        TaskSnapshot task = tasks.find(fence.projectId(), fence.taskUuid())
            .orElseThrow(() -> failure(
                "FILE_TASK_SNAPSHOT_CHANGED", "Task snapshot is no longer available."
            ));
        if (task.taskType() != expectedType || fence.taskType() != expectedType
            || task.state() != TaskState.RUNNING
            || !Objects.equals(task.leaseOwner(), fence.leaseOwner())
            || task.leaseEpoch() != fence.leaseEpoch()
            || !Objects.equals(task.leaseToken(), fence.leaseToken())) {
            throw failure(
                "FILE_TASK_SNAPSHOT_CHANGED", "Task execution fence no longer matches."
            );
        }
        List<TaskItemSnapshot> items = List.copyOf(
            tasks.items(task.projectId(), task.taskUuid())
        );
        if (items.isEmpty()) {
            throw failure("FILE_TASK_SNAPSHOT_CHANGED", "Task snapshot has no items.");
        }
        return new ExecutionSnapshot(task, items);
    }

    private void requireCurrentItem(
        ExecutionSnapshot snapshot,
        TaskItemSnapshot supplied
    ) {
        Objects.requireNonNull(supplied, "item");
        TaskItemSnapshot current = snapshot.items().stream()
            .filter(item -> item.ordinal() == supplied.ordinal())
            .findFirst()
            .orElseThrow(() -> failure(
                "FILE_TASK_SNAPSHOT_CHANGED", "Task item snapshot is no longer available."
            ));
        boolean same = current.databaseId() == supplied.databaseId()
            && current.projectId() == snapshot.task().projectId()
            && current.taskDatabaseId() == snapshot.task().databaseId()
            && current.resourceType() == supplied.resourceType()
            && Objects.equals(current.sourceFileId(), supplied.sourceFileId())
            && Objects.equals(current.sourceDirectoryId(), supplied.sourceDirectoryId())
            && Objects.equals(current.sourceRevisionId(), supplied.sourceRevisionId())
            && Objects.equals(current.sourceChecksum(), supplied.sourceChecksum())
            && Objects.equals(current.sourceSizeBytes(), supplied.sourceSizeBytes())
            && Objects.equals(current.relativePath(), supplied.relativePath())
            && Objects.equals(current.targetRelativePath(), supplied.targetRelativePath())
            && current.expectedRowVersion() == supplied.expectedRowVersion()
            && current.state() == FileTaskStore.ItemState.RUNNING;
        if (!same) {
            throw failure(
                "FILE_TASK_SNAPSHOT_CHANGED", "Task item frozen snapshot changed."
            );
        }
    }

    private LogicalDirectoryRecord requireTargetDirectory(TaskSnapshot task) {
        if (task.targetDirectoryId() == null || task.expectedTargetRowVersion() == null) {
            throw failure("FILE_TASK_TARGET_CHANGED", "Task target snapshot is incomplete.");
        }
        directories.lockDirectory(task.projectId(), task.targetDirectoryId());
        LogicalDirectoryRecord target = directories
            .findById(task.projectId(), task.targetDirectoryId())
            .filter(LogicalDirectoryRecord::active)
            .orElseThrow(() -> failure(
                "FILE_TASK_TARGET_CHANGED", "Task target directory is unavailable."
            ));
        if (!target.logicalObjectDirectory()
            && !isAuthoritativeWorkspaceRoot(task.projectId(), target)) {
            throw failure(
                "FILE_TASK_TARGET_CHANGED", "Task target directory is unavailable."
            );
        }
        if (target.rowVersion() != task.expectedTargetRowVersion()) {
            throw failure(
                "FILE_TASK_TARGET_CHANGED", "Task target directory version changed."
            );
        }
        return target;
    }

    private boolean isAuthoritativeWorkspaceRoot(
        Long projectId,
        LogicalDirectoryRecord target
    ) {
        if (!target.root()) {
            return false;
        }
        return directories.findWorkspace(projectId)
            .filter(workspace -> Objects.equals(workspace.projectId(), projectId))
            .filter(workspace -> Objects.equals(workspace.rootDirectoryId(), target.id()))
            .filter(workspace -> Set.of("LEGACY_COMPATIBLE", "READY")
                .contains(workspace.workspaceStatus().toUpperCase(Locale.ROOT)))
            .isPresent();
    }

    private LogicalDirectoryRecord requireDirectorySnapshot(TaskItemSnapshot item) {
        directories.lockDirectory(item.projectId(), item.sourceDirectoryId());
        LogicalDirectoryRecord source = directories
            .findById(item.projectId(), item.sourceDirectoryId())
            .filter(LogicalDirectoryRecord::active)
            .filter(LogicalDirectoryRecord::logicalObjectDirectory)
            .orElseThrow(() -> failure(
                "FILE_TASK_SOURCE_CHANGED", "Source directory is unavailable."
            ));
        if (source.rowVersion() != item.expectedRowVersion()
            || !Objects.equals(normalizePath(source.relativePath()),
                normalizePath(item.relativePath()))) {
            throw failure(
                "FILE_TASK_SOURCE_CHANGED", "Source directory snapshot changed."
            );
        }
        return source;
    }

    private RevisionContentAccessService.FixedContent validateFixedFile(
        TaskItemSnapshot item,
        boolean retainStream,
        boolean requireCurrent
    ) {
        FileRevisionRepository.FileState file = revisions.lockFile(
            item.projectId(), item.sourceFileId()
        );
        if (file == null || (requireCurrent && (
            file.rowVersion() == null
                || file.rowVersion() != item.expectedRowVersion()
                || !Objects.equals(file.currentRevisionId(), item.sourceRevisionId())
        ))) {
            throw failure("FILE_TASK_SOURCE_CHANGED", "Source file snapshot changed.");
        }
        if ("MODEL".equalsIgnoreCase(file.fileKind()) || file.modelManaged()) {
            throw failure(
                "FILE_TASK_MODEL_UNSUPPORTED",
                "MODEL files require their authoritative model workflow."
            );
        }
        FileRevisionRepository.RevisionRecord revision = revisions
            .findById(item.projectId(), item.sourceFileId(), item.sourceRevisionId())
            .orElseThrow(() -> failure(
                "FILE_TASK_REVISION_NOT_READY", "Frozen file revision is unavailable."
            ));
        if (!"READY".equalsIgnoreCase(revision.status())
            || revision.sizeBytes() != item.sourceSizeBytes()
            || !sameChecksum(revision.checksum(), item.sourceChecksum())) {
            throw failure(
                "FILE_TASK_REVISION_NOT_READY",
                "Frozen file revision is not the current READY content."
            );
        }
        RevisionContentAccessService.FixedContent fixed;
        try {
            fixed = revisionContent.openRevision(
                item.projectId(), item.sourceFileId(), item.sourceRevisionId(),
                item.sourceChecksum()
            );
        } catch (BusinessException exception) {
            throw failure(
                "FILE_TASK_REVISION_NOT_READY",
                "Frozen file revision cannot be read exactly.", exception
            );
        }
        if (!Objects.equals(fixed.projectId(), item.projectId())
            || !Objects.equals(fixed.fileId(), item.sourceFileId())
            || !Objects.equals(fixed.revisionId(), item.sourceRevisionId())
            || !sameChecksum(fixed.checksum(), item.sourceChecksum())
            || fixed.resource() == null || fixed.resource().resource() == null) {
            throw failure(
                "FILE_TASK_REVISION_NOT_READY", "Fixed revision grant changed."
            );
        }
        if (!retainStream) {
            try (InputStream ignored = fixed.resource().resource().getInputStream()) {
                // Opening the fixed resource proves the pinned object is still readable.
            } catch (IOException exception) {
                throw failure(
                    "FILE_TASK_REVISION_NOT_READY",
                    "Fixed revision content is unreadable.", exception
                );
            }
        }
        return fixed;
    }

    private void writeArchive(
        FileTaskExecutionControl control,
        List<TaskItemSnapshot> items,
        Path archive
    ) throws IOException {
        Set<String> entries = new HashSet<>();
        try (OutputStream output = Files.newOutputStream(archive);
             ZipOutputStream zip = new ZipOutputStream(output)) {
            for (TaskItemSnapshot item : items.stream()
                .sorted(Comparator.comparingInt(TaskItemSnapshot::ordinal)).toList()) {
                control.throwIfCancellationRequested();
                control.heartbeat();
                String path = normalizePath(item.relativePath());
                String entryName = item.resourceType() == ResourceType.DIRECTORY
                    ? path + "/" : path;
                if (!entries.add(entryName)) {
                    throw failure(
                        "FILE_TASK_ZIP_ENTRY_INVALID", "ZIP entry path is duplicated."
                    );
                }
                if (item.resourceType() == ResourceType.DIRECTORY) {
                    requireDirectorySnapshot(item);
                    ZipEntry entry = zipEntry(entryName);
                    zip.putNextEntry(entry);
                    zip.closeEntry();
                    continue;
                }
                RevisionContentAccessService.FixedContent fixed = validateFixedFile(
                    item, true, false
                );
                ZipEntry entry = zipEntry(entryName);
                zip.putNextEntry(entry);
                MessageDigest digest = sha256Digest();
                long copied;
                try (InputStream source = fixed.resource().resource().getInputStream();
                     DigestInputStream verified = new DigestInputStream(source, digest)) {
                    copied = transfer(verified, zip, control);
                }
                zip.closeEntry();
                if (copied != item.sourceSizeBytes()
                    || !HexFormat.of().formatHex(digest.digest())
                        .equals(item.sourceChecksum())) {
                    throw failure(
                        "FILE_TASK_REVISION_NOT_READY",
                        "Fixed revision bytes no longer match the task snapshot."
                    );
                }
            }
        }
    }

    private ItemResult fileResult(long projectId, Long fileId) {
        if (fileId == null) {
            throw failure("FILE_TASK_RESULT_MISSING", "NAS operation returned no file result.");
        }
        FileRecord result = files.findFile(projectId, fileId)
            .filter(FileRecord::objectStored)
            .orElseThrow(() -> failure(
                "FILE_TASK_RESULT_MISSING", "NAS file result is not object-backed."
            ));
        return new ItemResult(
            result.id(), null, result.currentRevisionId(), result.storageObjectId(),
            result.activeObjectVersionId()
        );
    }

    private static ItemResult appliedResult(TaskItemSnapshot item) {
        if (item.resultFileId() == null && item.resultDirectoryId() == null) {
            return null;
        }
        return new ItemResult(
            item.resultFileId(), item.resultDirectoryId(), item.resultRevisionId(),
            item.resultStorageObjectId(), item.resultObjectVersionId()
        );
    }

    private static FileTaskItemOutcome failed(FileTaskExecutionException failure) {
        return FileTaskItemOutcome.failed(failure.errorCode(), safeMessage(failure.getMessage()));
    }

    private static FileTaskItemOutcome failed(BusinessException failure) {
        return FileTaskItemOutcome.failed(
            safeCode(failure.getCode()), safeMessage(failure.getMessage())
        );
    }

    private static void requireAction(TaskSnapshot task, String expected) {
        if (!expected.equals(normalizedAction(task.actionCode()))) {
            throw failure("FILE_TASK_ACTION_INVALID", "Task action snapshot is invalid.");
        }
    }

    private static String sourceRoot(List<TaskItemSnapshot> items) {
        return items.stream()
            .filter(item -> item.resourceType() == ResourceType.DIRECTORY)
            .map(TaskItemSnapshot::relativePath)
            .map(DataHubFileTaskExecutionAdapter::normalizePath)
            .min(Comparator.comparingInt(DataHubFileTaskExecutionAdapter::pathDepth))
            .orElseThrow(() -> failure(
                "FILE_TASK_SOURCE_CHANGED",
                "Directory copy snapshot has no frozen root directory."
            ));
    }

    private static String parentPath(String path) {
        String normalized = normalizePath(path);
        int separator = normalized.lastIndexOf('/');
        return separator < 0 ? "" : normalized.substring(0, separator);
    }

    private static String relativeToRoot(String root, String path) {
        String normalizedRoot = normalizePath(root);
        String normalizedPath = normalizePath(path);
        if (normalizedPath.equals(normalizedRoot)) {
            return "";
        }
        String prefix = normalizedRoot + "/";
        if (!normalizedPath.startsWith(prefix)) {
            throw failure(
                "FILE_TASK_SOURCE_CHANGED",
                "Directory copy item is outside the frozen source root."
            );
        }
        return normalizedPath.substring(prefix.length());
    }

    private static String normalizePath(String value) {
        String path = value == null ? "" : value.trim().replace('\\', '/');
        while (path.contains("//")) {
            path = path.replace("//", "/");
        }
        if (path.isEmpty() || path.startsWith("/") || path.endsWith("/")
            || List.of(path.split("/")).stream()
                .anyMatch(part -> part.isBlank() || ".".equals(part) || "..".equals(part))) {
            throw failure("FILE_TASK_PATH_INVALID", "Task path snapshot is invalid.");
        }
        return path;
    }

    private static int pathDepth(String path) {
        return path.split("/").length;
    }

    private static String leafName(String path) {
        String normalized = normalizePath(path);
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    private static String joinPath(String parent, String name) {
        return parent == null || parent.isBlank() ? name : parent + "/" + name;
    }

    private static String itemIdempotencyKey(TaskSnapshot task, TaskItemSnapshot item) {
        return "ft." + task.taskUuid().toString().replace("-", "") + ".i." + item.ordinal();
    }

    private static String directoryIdempotencyKey(TaskSnapshot task, String destination) {
        return "ft." + task.taskUuid().toString().replace("-", "") + ".d."
            + sha256(destination).substring(0, 32);
    }

    private static ZipEntry zipEntry(String name) {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        return entry;
    }

    private static long transfer(
        InputStream input,
        OutputStream output,
        FileTaskExecutionControl control
    ) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0L;
        long nextHeartbeat = HEARTBEAT_BYTES;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (read == 0) {
                continue;
            }
            output.write(buffer, 0, read);
            total += read;
            if (total >= nextHeartbeat) {
                control.throwIfCancellationRequested();
                control.heartbeat();
                nextHeartbeat = total + HEARTBEAT_BYTES;
            }
        }
        return total;
    }

    private static String sha256(Path path) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream input = Files.newInputStream(path);
             DigestInputStream verified = new DigestInputStream(input, digest)) {
            verified.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String sha256(String value) {
        MessageDigest digest = sha256Digest();
        return HexFormat.of().formatHex(
            digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        );
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static boolean sameChecksum(String first, String second) {
        return normalizeChecksum(first).equals(normalizeChecksum(second));
    }

    private static String normalizeChecksum(String value) {
        String checksum = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return checksum.startsWith("sha256:") ? checksum.substring(7) : checksum;
    }

    private static String normalizedAction(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static void requireWrittenZip(
        StorageService.ObjectWriteResult object,
        String checksum,
        long sizeBytes
    ) {
        if (object == null || !sameChecksum(checksum, object.checksum())
            || object.sizeBytes() == null || object.sizeBytes() != sizeBytes) {
            throw failure(
                "FILE_TASK_ZIP_VERIFY_FAILED",
                "Stored ZIP does not match the generated artifact."
            );
        }
    }

    private static String safeCode(String value) {
        if (value == null || value.isBlank()) {
            return "FILE_TASK_EXECUTION_FAILED";
        }
        String code = value.trim();
        return code.length() <= 64 ? code : code.substring(0, 64);
    }

    private static String safeMessage(String value) {
        if (value == null || value.isBlank()) {
            return "File task execution failed.";
        }
        String message = value.trim();
        return message.length() <= 1000 ? message : message.substring(0, 1000);
    }

    private static FileTaskExecutionException failure(String code, String message) {
        return new FileTaskExecutionException(code, message);
    }

    private static FileTaskExecutionException failure(
        String code,
        String message,
        Throwable cause
    ) {
        return new FileTaskExecutionException(code, message, cause);
    }

    private record ExecutionSnapshot(
        TaskSnapshot task,
        List<TaskItemSnapshot> items
    ) {
    }

    private static final class HeartbeatInputStream extends FilterInputStream {

        private final FileTaskExecutionControl control;
        private long bytesUntilHeartbeat = HEARTBEAT_BYTES;

        private HeartbeatInputStream(
            InputStream input,
            FileTaskExecutionControl control
        ) {
            super(input);
            this.control = control;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) {
                afterRead(1L);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0) {
                afterRead(read);
            }
            return read;
        }

        private void afterRead(long bytesRead) {
            bytesUntilHeartbeat -= bytesRead;
            if (bytesUntilHeartbeat <= 0L) {
                control.throwIfCancellationRequested();
                control.heartbeat();
                bytesUntilHeartbeat = HEARTBEAT_BYTES;
            }
        }
    }
}
