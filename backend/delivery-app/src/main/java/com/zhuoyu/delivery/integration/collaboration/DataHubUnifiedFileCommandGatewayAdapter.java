package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.datasteward.storage.ResourceHandoff;
import com.zhuoyu.delivery.integration.collaboration.uploadnotifications.CollaborationUploadNotifications;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileCommandGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeApplicationService;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeDtos;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskApplicationService;
import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore;
import com.zhuoyu.delivery.datasteward.nas.application.ControlledNasApplicationService;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadFacade;
import com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DataHubUnifiedFileCommandGatewayAdapter implements UnifiedFileCommandGateway {

    private static final String TRASH_CURSOR_CONTEXT = "collaboration-trash-v1";
    private static final int TASK_PAGE_SIZE = 200;
    private static final int TASK_ITEM_LIMIT = 5_000;
    private static final long ZIP_SIZE_LIMIT_BYTES = 20L * 1024L * 1024L * 1024L;

    private final ControlledNasApplicationService nas;
    private final LogicalDirectoryRepository directories;
    private final ControlledNasRepository repository;
    private final ResumableUploadFacade uploads;
    private final ProjectChangeApplicationService changes;
    private final FileRevisionApplicationService revisions;
    private final FileTaskApplicationService fileTasks;
    private final StorageService storage;
    private final UnifiedFileAccessTargetGateway accessTargets;
    private final UnifiedFileQueryGateway fileQueries;
    private final UnifiedFileOpaqueCodec codec;

    private TemporaryModelUploadPolicy temporaryModelUploads;
    private CollaborationUploadNotifications uploadNotifications;
    private CollaborationFileClassificationGatewayAdapter fileClassification;

    @org.springframework.beans.factory.annotation.Autowired
    public void setTemporaryModelUploads(TemporaryModelUploadPolicy policy) {
        this.temporaryModelUploads = policy;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setUploadNotifications(CollaborationUploadNotifications notifications) {
        this.uploadNotifications = notifications;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFileClassification(CollaborationFileClassificationGatewayAdapter fileClassification) {
        this.fileClassification = fileClassification;
    }

    public DataHubUnifiedFileCommandGatewayAdapter(
        ControlledNasApplicationService nas,
        LogicalDirectoryRepository directories,
        ControlledNasRepository repository,
        ResumableUploadFacade uploads,
        ProjectChangeApplicationService changes,
        FileRevisionApplicationService revisions,
        FileTaskApplicationService fileTasks,
        StorageService storage,
        UnifiedFileAccessTargetGateway accessTargets,
        UnifiedFileQueryGateway fileQueries,
        UnifiedFileOpaqueCodec codec
    ) {
        this.nas = nas;
        this.directories = directories;
        this.repository = repository;
        this.uploads = uploads;
        this.changes = changes;
        this.revisions = revisions;
        this.fileTasks = fileTasks;
        this.storage = storage;
        this.accessTargets = accessTargets;
        this.fileQueries = fileQueries;
        this.codec = codec;
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult createDirectory(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.CreateDirectoryRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        DirectoryTarget parent = requireDirectory(
            projectId, request.parentDirectoryId(), request.expectedParentRowVersion()
        );
        ControlledNasDtos.LogicalDirectoryResponse created = translate(() ->
            nas.createLogicalDirectoryIdempotent(
                userId,
                projectId,
                idempotencyKey,
                new ControlledNasDtos.LogicalDirectoryCreateRequest(
                    parent.record().id(), request.name(), null, true
                )
            )
        );
        changes.recordCommandChange(
            userId, projectId, "DIRECTORY", created.directoryId(),
            "directory.changed", "create-dir:" + idempotencyKey
        );
        return directoryResult(projectId, FileAction.CREATE_DIR, created.directoryId());
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult renameDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        UnifiedFileCommandDtos.RenameRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        DirectoryTarget source = requireDirectory(projectId, directoryId, request.expectedRowVersion());
        translate(() -> nas.updateLogicalDirectory(
            userId,
            projectId,
            source.record().id(),
            new ControlledNasDtos.LogicalDirectoryUpdateRequest(
                request.name(), source.record().parentId(), source.record().sortOrder(), true
            )
        ));
        recordDirectoryChange(
            userId, projectId, source.record().id(), "rename", request.expectedRowVersion()
        );
        return directoryResult(projectId, FileAction.RENAME, source.record().id());
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult moveDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        UnifiedFileCommandDtos.MoveRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        DirectoryTarget source = requireDirectory(projectId, directoryId, request.expectedRowVersion());
        DirectoryTarget target = requireDirectory(
            projectId, request.targetDirectoryId(), request.expectedTargetRowVersion()
        );
        translate(() -> nas.updateLogicalDirectory(
            userId,
            projectId,
            source.record().id(),
            new ControlledNasDtos.LogicalDirectoryUpdateRequest(
                source.record().displayName(), target.record().id(), source.record().sortOrder(), true
            )
        ));
        recordDirectoryChange(
            userId, projectId, source.record().id(), "move", request.expectedRowVersion()
        );
        return directoryResult(projectId, FileAction.MOVE, source.record().id());
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult trashDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        UnifiedFileCommandDtos.TrashRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        DirectoryTarget source = requireDirectory(projectId, directoryId, request.expectedRowVersion());
        ControlledNasDtos.NasOperationResponse operation = translate(() -> nas.quarantineDirectory(
            userId,
            projectId,
            new ControlledNasDtos.DirectoryQuarantineRequest(
                source.record().relativePath(), request.reason(), true
            )
        ));
        recordDirectoryChange(
            userId, projectId, source.record().id(), "trash", request.expectedRowVersion()
        );
        return trashedResult(projectId, FileAction.TRASH, directoryId, null, operation);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult renameFile(
        Long userId,
        Long projectId,
        String fileId,
        UnifiedFileCommandDtos.RenameRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        FileTarget target = requireFile(projectId, fileId, request.expectedRowVersion());
        if ("MODEL".equalsIgnoreCase(target.record().fileKind()) && temporaryModelUploads != null
            && temporaryModelUploads.isTemporary(projectId)
            && !TemporaryModelUploadPolicy.extension(target.record().originalName())
                .equals(TemporaryModelUploadPolicy.extension(request.name()))) {
            throw new BusinessException("FILE_MODEL_EXTENSION_IMMUTABLE", "模型重命名不能改变文件格式", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        translate(() -> nas.renameFile(
            userId,
            projectId,
            target.resolved().internalFileId(),
            new ControlledNasDtos.FileRenameRequest(request.name(), true)
        ));
        recordFileChange(
            userId, projectId, target.resolved().internalFileId(), "rename",
            request.expectedRowVersion()
        );
        return fileResult(projectId, FileAction.RENAME, fileId);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult moveFile(
        Long userId,
        Long projectId,
        String fileId,
        UnifiedFileCommandDtos.MoveRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        FileTarget source = requireFile(projectId, fileId, request.expectedRowVersion());
        DirectoryTarget target = requireDirectory(
            projectId, request.targetDirectoryId(), request.expectedTargetRowVersion()
        );
        translate(() -> nas.moveFile(
            userId,
            projectId,
            source.resolved().internalFileId(),
            new ControlledNasDtos.FileMoveRequest(target.record().relativePath(), true)
        ));
        recordFileChange(
            userId, projectId, source.resolved().internalFileId(), "move",
            request.expectedRowVersion()
        );
        return fileResult(projectId, FileAction.MOVE, fileId);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult copyFile(
        Long userId,
        Long projectId,
        String fileId,
        String idempotencyKey,
        UnifiedFileCommandDtos.CopyFileRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        FileTarget source = requireFile(projectId, fileId, request.expectedSourceRowVersion());
        DirectoryTarget target = requireDirectory(
            projectId, request.targetDirectoryId(), request.expectedTargetRowVersion()
        );
        ControlledNasDtos.NasOperationResponse operation = translate(() -> nas.copyFile(
            userId,
            projectId,
            source.resolved().internalFileId(),
            new ControlledNasDtos.FileCopyRequest(
                target.record().relativePath(), request.targetName(), idempotencyKey, true
            )
        ));
        ControlledNasRepository.FileRecord copied = operation.fileId() == null
            ? null
            : repository.findFile(projectId, operation.fileId()).orElse(null);
        if (copied == null || copied.currentRevisionId() == null || !copied.objectStored()) {
            throw resourceNotFound();
        }
        changes.recordCommandChange(
            userId, projectId, "FILE", copied.id(), "file.updated",
            "copy-file:" + idempotencyKey
        );
        UnifiedFileAccessTargetGateway.ResolvedTarget resolved = accessTargets.resolveInternal(
            projectId, copied.id(), copied.currentRevisionId()
        );
        return fileResult(projectId, FileAction.COPY, resolved.fileId());
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult trashFile(
        Long userId,
        Long projectId,
        String fileId,
        UnifiedFileCommandDtos.TrashRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        FileTarget source = requireFile(projectId, fileId, request.expectedRowVersion());
        ControlledNasDtos.NasOperationResponse operation = translate(() -> nas.quarantineFile(
            userId,
            projectId,
            source.resolved().internalFileId(),
            new ControlledNasDtos.FileQuarantineRequest(request.reason(), true)
        ));
        recordFileChange(
            userId, projectId, source.resolved().internalFileId(), "trash",
            request.expectedRowVersion()
        );
        return trashedResult(projectId, FileAction.TRASH, null, fileId, operation);
    }

    @Override
    @Transactional(readOnly = true)
    public UnifiedFileCommandDtos.TrashPage trash(
        Long userId,
        Long projectId,
        String cursor,
        int limit
    ) {
        String namespace = directories.requireWorkspaceNamespace(projectId);
        int offset = cursor == null || cursor.isBlank()
            ? 0
            : decodeCursor(namespace, cursor);
        int pageSize = Math.max(1, Math.min(limit, 100));
        List<ControlledNasDtos.NasQuarantineRecordResponse> fetched = nas
            .listQuarantineRecords(userId, projectId, "QUARANTINED", pageSize + 1, offset);
        boolean hasMore = fetched.size() > pageSize;
        List<UnifiedFileCommandDtos.TrashEntry> items = fetched.stream()
            .limit(pageSize)
            .map(item -> new UnifiedFileCommandDtos.TrashEntry(
                codec.trashHandle(namespace, item.quarantineRecordId()),
                item.targetType(),
                item.displayName(),
                item.status(),
                item.reason(),
                iso(item.quarantineUntil()),
                iso(item.createdAt()),
                item.rowVersion()
            ))
            .toList();
        return new UnifiedFileCommandDtos.TrashPage(
            items,
            hasMore ? codec.cursor(namespace, TRASH_CURSOR_CONTEXT, offset + pageSize) : null,
            hasMore
        );
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult restore(
        Long userId,
        Long projectId,
        String trashEntryId,
        UnifiedFileCommandDtos.RestoreRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        ControlledNasRepository.QuarantineRecord record = repository
            .findQuarantineRecordForUpdate(projectId, trashDigest(trashEntryId))
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::trashNotFound);
        requireVersion(request.expectedRowVersion(), record.rowVersion());
        ControlledNasRepository.FileRecord file = record.fileId() == null
            ? null
            : repository.findFile(projectId, record.fileId()).orElse(null);
        translate(() -> nas.restoreQuarantine(userId, projectId, record.id(), true));
        if (file != null && file.currentRevisionId() != null) {
            changes.recordCommandChange(
                userId, projectId, "FILE", file.id(), "file.available",
                "restore-file:" + record.id() + ":" + request.expectedRowVersion()
            );
            UnifiedFileAccessTargetGateway.ResolvedTarget resolved = accessTargets.resolveInternal(
                projectId, file.id(), file.currentRevisionId()
            );
            return fileResult(projectId, FileAction.RESTORE, resolved.fileId());
        }
        if (record.directoryId() != null) {
            changes.recordCommandChange(
                userId, projectId, "DIRECTORY", record.directoryId(),
                "directory.changed",
                "restore-dir:" + record.id() + ":" + request.expectedRowVersion()
            );
            return directoryResult(projectId, FileAction.RESTORE, record.directoryId());
        }
        throw resourceNotFound();
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.UploadSession prepareUpload(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.PrepareUploadRequest request
    ) {
        if (request == null || request.entries() == null || request.entries().isEmpty()) {
            throw invalidContext();
        }
        request.entries().forEach(entry -> {
            if (entry == null) {
                throw invalidContext();
            }
            if (temporaryModelUploads != null && temporaryModelUploads.isTemporary(projectId)
                && isModelUpload(entry.originalName(), entry.contentType())) {
                TemporaryModelUploadPolicy.requireSupportedStorageFormat(entry.originalName());
            } else {
                requireOrdinaryUpload(entry);
            }
            requireDirectory(projectId, entry.targetDirectoryId(), entry.expectedTargetRowVersion());
        });
        ResumableUploadFacade.UploadSessionView result = translate(() -> uploads.prepare(
            new ResumableUploadFacade.PrepareRequest(
                userId,
                projectId,
                idempotencyKey,
                request.entries().stream().map(entry -> new ResumableUploadFacade.PrepareEntryRequest(
                    entry.targetDirectoryId(),
                    entry.requestedRelativePath(),
                    entry.originalName(),
                    entry.contentType(),
                    entry.declaredSizeBytes(),
                    entry.declaredChecksum()
                )).toList()
            )
        ));
        return uploadSession(result);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.UploadPart storeUploadPart(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal,
        int partNumber,
        String checksum,
        String contentType,
        long contentLength,
        InputStream content
    ) {
        ResumableUploadFacade.UploadPartView result = translate(() -> uploads.storePart(
            new ResumableUploadFacade.StorePartRequest(
                userId, projectId, sessionId, entryOrdinal, partNumber,
                checksum, contentType, contentLength
            ),
            content
        ));
        return new UnifiedFileCommandDtos.UploadPart(
            result.partNumber(), result.receivedBytes(), result.idempotent(), result.state()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public UnifiedFileCommandDtos.UploadSession uploadSession(
        Long userId,
        Long projectId,
        String sessionId
    ) {
        return uploadSession(translate(() -> uploads.readSession(
            new ResumableUploadFacade.ReadSessionRequest(userId, projectId, sessionId)
        )));
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.UploadEntry finalizeUploadEntry(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal
    ) {
        var entry = translate(() -> uploads.finalizeEntry(
            new ResumableUploadFacade.FinalizeEntryRequest(
                userId, projectId, sessionId, entryOrdinal
            )
        ));
        return uploadResult(userId, projectId, sessionId, entry);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.UploadEntry resolveUploadConflict(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal,
        UnifiedFileCommandDtos.ConflictDecisionRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        var entry = translate(() -> uploads.resolveConflict(
            new ResumableUploadFacade.ConflictDecisionRequest(
                userId, projectId, sessionId, entryOrdinal, request.action()
            )
        ));
        return uploadResult(userId, projectId, sessionId, entry);
    }

    private UnifiedFileCommandDtos.UploadEntry uploadResult(Long userId, Long projectId, String sessionId,
                                                           ResumableUploadFacade.UploadEntryView entry) {
        if (uploadNotifications != null && "AVAILABLE".equals(entry.state())) {
            uploadNotifications.recordAvailable(userId, projectId, sessionId, entry.entryOrdinal());
        }
        if (fileClassification != null && "AVAILABLE".equals(entry.state())) {
            fileClassification.autoClassifyUploadedFile(projectId, sessionId, entry.entryOrdinal(), entry.originalName());
        }
        return uploadEntry(entry);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.UploadSession changeUploadState(
        Long userId,
        Long projectId,
        String sessionId,
        String action
    ) {
        return uploadSession(translate(() -> uploads.changeSessionState(
            new ResumableUploadFacade.ChangeSessionStateRequest(
                userId, projectId, sessionId, action
            )
        )));
    }

    @Override
    @Transactional(readOnly = true)
    public UnifiedFileCommandDtos.ProjectChanges changes(
        Long userId,
        Long projectId,
        String afterCursor,
        int limit
    ) {
        ProjectChangeDtos.ProjectChangesDto result = changes.poll(
            userId, projectId, afterCursor, limit
        );
        return new UnifiedFileCommandDtos.ProjectChanges(
            result.items().stream().map(item -> new UnifiedFileCommandDtos.ProjectChange(
                item.cursor(), item.eventType().name(), item.resourceType().name(),
                iso(item.occurredAt())
            )).toList(),
            result.nextCursor(),
            iso(result.cursorExpiresAt()),
            result.hasMore(),
            result.requiresFullRefresh()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public UnifiedFileCommandDtos.FileVersionPage versions(
        Long userId,
        Long projectId,
        String fileId
    ) {
        UnifiedFileAccessTargetGateway.ResolvedTarget current = accessTargets
            .resolveCurrent(projectId, fileId);
        ControlledNasRepository.FileRecord file = repository
            .findFile(projectId, current.internalFileId())
            .filter(ControlledNasRepository.FileRecord::objectStored)
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        requireVersionableFile(projectId, file);
        String namespace = directories.requireWorkspaceNamespace(projectId);
        FileDirectoryIdentityMode mode = identityMode(fileId);
        List<UnifiedFileCommandDtos.FileVersion> items = revisions
            .listRevisions(projectId, current.internalFileId())
            .stream()
            .map(revision -> version(namespace, mode, file.currentRevisionId(), revision))
            .toList();
        return new UnifiedFileCommandDtos.FileVersionPage(
            String.valueOf(projectId),
            fileId,
            file.currentRevisionId() == null
                ? null
                : codec.revisionHandle(namespace, file.currentRevisionId(), mode),
            file.rowVersion(),
            items
        );
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.UploadSession prepareVersionUpload(
        Long userId,
        Long projectId,
        String fileId,
        String idempotencyKey,
        UnifiedFileCommandDtos.PrepareVersionUploadRequest request
    ) {
        if (request == null || request.expectedFileRowVersion() == null
            || request.declaredSizeBytes() <= 0) {
            throw invalidContext();
        }
        FileTarget target = requireVersionableFile(
            projectId, fileId, request.expectedFileRowVersion()
        );
        if (isTemporaryProjectModelFile(projectId, target.record())) {
            TemporaryModelUploadPolicy.requireSupportedStorageFormat(target.record().originalName());
        } else if (isModelUpload(target.record().originalName(), request.contentType())) {
            throw modelVersionUploadRequired();
        }
        String directoryId = directories.uploadDirectoryHandle(
            projectId, target.record().logicalDirectoryId()
        );
        ResumableUploadFacade.UploadSessionView result = translate(() -> uploads.prepareVersion(
            new ResumableUploadFacade.VersionPrepareRequest(
                userId,
                projectId,
                idempotencyKey,
                target.resolved().internalFileId(),
                request.expectedFileRowVersion(),
                new ResumableUploadFacade.PrepareEntryRequest(
                    directoryId,
                    "",
                    target.record().originalName(),
                    request.contentType(),
                    request.declaredSizeBytes(),
                    request.declaredChecksum()
                )
            )
        ));
        return uploadSession(result);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.CommandResult switchCurrentVersion(
        Long userId,
        Long projectId,
        String fileId,
        String revisionId,
        UnifiedFileCommandDtos.SwitchCurrentVersionRequest request
    ) {
        if (request == null) {
            throw invalidContext();
        }
        UnifiedFileAccessTargetGateway.ResolvedTarget target = accessTargets
            .resolveRevision(projectId, fileId, revisionId);
        ControlledNasRepository.FileRecord file = repository
            .findFileForUpdate(projectId, target.internalFileId())
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        requireVersionableFile(projectId, file);
        translate(() -> revisions.switchCurrentRevision(
            projectId,
            target.internalFileId(),
            target.internalRevisionId(),
            request.expectedFileRowVersion(),
            userId
        ));
        return fileResult(projectId, FileAction.SWITCH_CURRENT, fileId);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.FileTask copyDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        String idempotencyKey,
        UnifiedFileCommandDtos.DirectoryCopyRequest request
    ) {
        if (request == null || request.targetName() == null || request.targetName().isBlank()) {
            throw invalidContext();
        }
        DirectoryTarget source = requireDirectory(
            projectId, directoryId, request.expectedSourceRowVersion()
        );
        DirectoryTarget target = requireDirectory(
            projectId, request.targetDirectoryId(), request.expectedTargetRowVersion()
        );
        if (sameOrChild(target.record().relativePath(), source.record().relativePath())) {
            throw directoryCycle();
        }
        List<FileTaskStore.TaskItemInput> items = new ArrayList<>();
        items.add(directoryTaskItem(1, source.record(), source.record().relativePath()));
        snapshotDirectory(
            projectId, source.handle(), source.record().relativePath(),
            null, items, new HashSet<>(), true
        );
        return fileTask(fileTasks.createDirectoryCopy(
            new FileTaskApplicationService.CreateTaskCommand(
                projectId, idempotencyKey, userId, items, "COPY",
                target.record().id(), request.targetName(), target.record().rowVersion()
            )
        ));
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.BatchCommandResult batch(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.BatchCommandRequest request
    ) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw invalidContext();
        }
        String action = normalizeBatchAction(request.action());
        DirectoryTarget target = null;
        if (!"TRASH".equals(action)) {
            target = requireDirectory(
                projectId, request.targetDirectoryId(), request.expectedTargetRowVersion()
            );
        }
        List<FileTaskStore.TaskItemInput> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (UnifiedFileCommandDtos.BatchCommandItem item : request.items()) {
            if (item == null || item.resourceType() == null) {
                throw invalidContext();
            }
            String resourceType = item.resourceType().trim().toUpperCase(Locale.ROOT);
            if ("FILE".equals(resourceType)) {
                items.add(snapshotCurrentFile(
                    projectId, item.resourceId(), item.expectedRowVersion(),
                    items.size() + 1, null, item.targetName(), false
                ));
            } else if ("DIRECTORY".equals(resourceType)) {
                DirectoryTarget source = requireDirectory(
                    projectId, item.resourceId(), item.expectedRowVersion()
                );
                if (target != null
                    && sameOrChild(target.record().relativePath(), source.record().relativePath())) {
                    throw directoryCycle();
                }
                String targetPath = "COPY".equals(action)
                    ? firstText(item.targetName(), source.record().displayName())
                    : null;
                items.add(directoryTaskItem(
                    items.size() + 1, source.record(), source.record().relativePath(), targetPath
                ));
                if ("COPY".equals(action)) {
                    String key = "DIRECTORY:" + source.record().id();
                    if (!seen.add(key)) {
                        throw invalidContext();
                    }
                    snapshotDirectory(
                        projectId, source.handle(), source.record().relativePath(),
                        targetPath, items, seen, true
                    );
                }
            } else {
                throw invalidContext();
            }
            requireTaskQuota(items);
        }
        FileTaskApplicationService.TaskView task = fileTasks.createBatch(
            new FileTaskApplicationService.CreateTaskCommand(
                projectId, idempotencyKey, userId, items, action,
                target == null ? null : target.record().id(), null,
                target == null ? null : target.record().rowVersion()
            )
        );
        return batchResult(task);
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.FileTask prepareZip(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.ZipPrepareRequest request
    ) {
        if (request == null || request.selections() == null || request.selections().isEmpty()) {
            throw invalidContext();
        }
        List<FileTaskStore.TaskItemInput> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (UnifiedFileCommandDtos.ZipSelection selection : request.selections()) {
            if (selection == null || selection.resourceType() == null) {
                throw invalidContext();
            }
            String type = selection.resourceType().trim().toUpperCase(Locale.ROOT);
            if ("FILE".equals(type)) {
                String key = "FILE:" + selection.resourceId() + ":" + selection.revisionId();
                if (!seen.add(key)) {
                    continue;
                }
                items.add(snapshotRevisionFile(
                    projectId, selection.resourceId(), selection.revisionId(),
                    selection.expectedRowVersion(), items.size() + 1, null, null, false
                ));
            } else if ("DIRECTORY".equals(type)) {
                DirectoryTarget directory = requireDirectory(
                    projectId, selection.resourceId(), selection.expectedRowVersion()
                );
                String key = "DIRECTORY:" + directory.record().id();
                if (!seen.add(key)) {
                    continue;
                }
                items.add(directoryTaskItem(
                    items.size() + 1, directory.record(), directory.record().displayName()
                ));
                snapshotDirectory(
                    projectId, directory.handle(), directory.record().displayName(),
                    null, items, seen, true
                );
            } else {
                throw invalidContext();
            }
            requireZipQuota(items);
        }
        return fileTask(fileTasks.createZip(
            new FileTaskApplicationService.CreateTaskCommand(
                projectId, idempotencyKey, userId, items
            )
        ));
    }

    @Override
    @Transactional(readOnly = true)
    public UnifiedFileCommandDtos.FileTask task(Long userId, Long projectId, String taskId) {
        return fileTask(fileTasks.read(projectId, taskUuid(taskId)));
    }

    @Override
    @Transactional(readOnly = true)
    public FileAction requiredActionForTask(Long userId, Long projectId, String taskId) {
        FileTaskStore.TaskSnapshot task = fileTasks.read(projectId, taskUuid(taskId)).task();
        return switch (task.taskType()) {
            case DIRECTORY_COPY -> FileAction.COPY;
            case ZIP -> FileAction.ZIP;
            case OFFICE_PREVIEW -> FileAction.PREVIEW;
            case BATCH -> batchFileAction(task.actionCode());
        };
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.FileTask cancelTask(
        Long userId,
        Long projectId,
        String taskId,
        UnifiedFileCommandDtos.CancelTaskRequest request
    ) {
        if (request == null || request.expectedRowVersion() == null
            || request.expectedRowVersion() < 0L) {
            throw invalidContext();
        }
        return fileTask(fileTasks.cancel(
            projectId, taskUuid(taskId), request.expectedRowVersion()
        ));
    }

    @Override
    @Transactional
    public UnifiedFileCommandDtos.ZipDownloadTicket zipDownloadTicket(
        Long userId,
        Long projectId,
        String taskId
    ) {
        UUID uuid = taskUuid(taskId);
        validateZipTaskSources(projectId, uuid);
        FileTaskApplicationService.IssuedDownloadTicket ticket = fileTasks
            .issueZipDownloadTicket(projectId, uuid, userId);
        return new UnifiedFileCommandDtos.ZipDownloadTicket(
            String.valueOf(projectId), taskId,
            "/api/collaboration/projects/" + projectId
                + "/files-v2/zip-content/" + ticket.token(),
            iso(ticket.expiresAt()), true
        );
    }

    @Override
    @Transactional
    public UnifiedFileCommandGateway.ZipContent openZipContent(
        Long userId,
        Long projectId,
        String ticket,
        String rangeHeader
    ) {
        com.zhuoyu.delivery.datasteward.filetask.ZipTaskArtifactStore.DownloadGrant grant =
            fileTasks.consumeZipDownloadTicket(ticket, userId)
                .filter(value -> java.util.Objects.equals(value.projectId(), projectId))
                .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        validateZipTaskSources(projectId, grant.taskUuid());
        ByteRange range = parseRange(rangeHeader, grant.sizeBytes());
        StorageService.StoredRangeResource content = storage.openExactFileTaskZipObjectRange(
            grant.storageObjectId(), "application/zip", grant.sizeBytes(), grant.checksum(),
            range.offset(), range.length()
        );
        return ResourceHandoff.complete(content.resource(), () -> {
            if (content.totalLength() != grant.sizeBytes()
                || content.offset() != range.offset()
                || content.contentLength() != range.length()) {
                throw resourceNotFound();
            }
            return new UnifiedFileCommandGateway.ZipContent(
                content.resource(), "application/zip", content.totalLength(),
                content.offset(), content.contentLength()
            );
        });
    }

    private void validateZipTaskSources(Long projectId, UUID taskUuid) {
        FileTaskApplicationService.TaskView task = fileTasks.read(projectId, taskUuid);
        if (task == null || task.task() == null
            || task.task().taskType() != FileTaskStore.TaskType.ZIP) {
            throw resourceNotFound();
        }
        if (task.task().state() != FileTaskStore.TaskState.SUCCEEDED) {
            throw zipNotReady();
        }
        for (FileTaskStore.TaskItemSnapshot item : task.items()) {
            if (item.resourceType() == FileTaskStore.ResourceType.DIRECTORY) {
                LogicalDirectoryRepository.LogicalDirectoryRecord directory = directories
                    .findById(projectId, item.sourceDirectoryId())
                    .filter(LogicalDirectoryRepository.LogicalDirectoryRecord::active)
                    .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
                if (directory.rowVersion() != item.expectedRowVersion()) {
                    throw resourceNotFound();
                }
                continue;
            }
            ControlledNasRepository.FileRecord file = repository.findFileForUpdate(
                projectId, item.sourceFileId()
            ).orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
            if (file.rowVersion() != item.expectedRowVersion()
                || "MODEL".equalsIgnoreCase(file.fileKind())
                || isModelUpload(file.originalName(), file.mimeType())) {
                throw resourceNotFound();
            }
            FileRevisionRepository.RevisionRecord revision = revisions
                .requireRevision(projectId, item.sourceFileId(), item.sourceRevisionId());
            if (!"READY".equalsIgnoreCase(revision.status())
                || revision.sizeBytes() != item.sourceSizeBytes()
                || !normalizedDigest(revision.checksum()).equals(item.sourceChecksum())) {
                throw resourceNotFound();
            }
            try {
                revisions.requireReadableRevision(projectId, file.id(), revision.id());
            } catch (BusinessException exception) {
                throw resourceNotFound();
            }
        }
    }

    private UnifiedFileCommandDtos.FileVersion version(
        String namespace,
        FileDirectoryIdentityMode mode,
        Long currentRevisionId,
        FileRevisionRepository.RevisionRecord revision
    ) {
        return new UnifiedFileCommandDtos.FileVersion(
            codec.revisionHandle(namespace, revision.id(), mode),
            revision.revisionNo(),
            revision.versionLabel(),
            revision.originalName(),
            revision.mimeType(),
            revision.sizeBytes(),
            revision.checksum(),
            revision.status(),
            iso(revision.uploadedAt()),
            iso(revision.processedAt()),
            Objects.equals(currentRevisionId, revision.id())
        );
    }

    private void snapshotDirectory(
        Long projectId,
        String directoryHandle,
        String relativePrefix,
        String targetPrefix,
        List<FileTaskStore.TaskItemInput> items,
        Set<String> seen,
        boolean rejectModels
    ) {
        String cursor = null;
        do {
            UnifiedFileDtos.BrowserPage page = fileQueries.entries(
                projectId, directoryHandle, TASK_PAGE_SIZE, cursor
            );
            if (page == null || page.currentDirectoryAccess() == null
                || page.items() == null
                || !Objects.equals(String.valueOf(projectId), page.projectId())
                || !Objects.equals(
                    directoryHandle,
                    page.currentDirectoryAccess().identity().directoryId()
                )) {
                throw resourceNotFound();
            }
            for (UnifiedFileDtos.BrowserEntry entry : page.items()) {
                if (entry == null || entry.access() == null || entry.access().identity() == null) {
                    throw resourceNotFound();
                }
                String childPath = relativePrefix + "/" + entry.name();
                String childTargetPath = targetPrefix == null
                    ? null
                    : targetPrefix + "/" + entry.name();
                if ("DIRECTORY".equalsIgnoreCase(entry.access().resourceType())) {
                    String childHandle = entry.access().identity().directoryId();
                    DirectoryTarget child = requireDirectory(
                        projectId, childHandle, entry.access().rowVersion()
                    );
                    String key = "DIRECTORY:" + child.record().id();
                    if (!seen.add(key)) {
                        throw directoryCycle();
                    }
                    items.add(directoryTaskItem(
                        items.size() + 1, child.record(), childPath, childTargetPath
                    ));
                    requireTaskQuota(items);
                    snapshotDirectory(
                        projectId, childHandle, childPath, childTargetPath,
                        items, seen, rejectModels
                    );
                } else if ("FILE".equalsIgnoreCase(entry.access().resourceType())) {
                    String fileId = entry.access().identity().fileId();
                    String revisionId = entry.access().identity().revisionId();
                    String key = "FILE:" + fileId + ":" + revisionId;
                    if (!seen.add(key)) {
                        continue;
                    }
                    items.add(snapshotRevisionFile(
                        projectId, fileId, revisionId, entry.access().rowVersion(),
                        items.size() + 1, childPath, childTargetPath, !rejectModels
                    ));
                    requireTaskQuota(items);
                } else {
                    throw resourceNotFound();
                }
            }
            cursor = page.hasMore() ? page.nextCursor() : null;
            if (page.hasMore() && (cursor == null || cursor.isBlank())) {
                throw invalidContext();
            }
        } while (cursor != null);
    }

    private FileTaskStore.TaskItemInput snapshotCurrentFile(
        Long projectId,
        String fileId,
        Long expectedRowVersion,
        int ordinal,
        String sourceRelativePath,
        String targetRelativePath,
        boolean allowModel
    ) {
        FileTarget target = requireFile(projectId, fileId, expectedRowVersion);
        if (!allowModel && "MODEL".equalsIgnoreCase(target.record().fileKind())) {
            throw zipSourceInvalid();
        }
        return fileTaskItem(
            ordinal,
            target.resolved().internalFileId(),
            target.resolved().internalRevisionId(),
            normalizedDigest(firstText(
                target.record().activeObjectChecksum(), target.record().checksum()
            )),
            firstLong(target.record().activeObjectSizeBytes(), target.record().sizeBytes()),
            firstText(sourceRelativePath, target.record().originalName()),
            targetRelativePath,
            target.record().rowVersion()
        );
    }

    private FileTaskStore.TaskItemInput snapshotRevisionFile(
        Long projectId,
        String fileId,
        String revisionId,
        Long expectedRowVersion,
        int ordinal,
        String relativePath,
        String targetRelativePath,
        boolean allowModel
    ) {
        if (revisionId == null || revisionId.isBlank()) {
            return snapshotCurrentFile(
                projectId, fileId, expectedRowVersion, ordinal, relativePath,
                targetRelativePath, allowModel
            );
        }
        UnifiedFileDtos.FileDetail detail = fileQueries.detail(projectId, fileId);
        UnifiedFileAccessTargetGateway.ResolvedTarget resolved = accessTargets
            .resolveRevision(projectId, fileId, revisionId);
        ControlledNasRepository.FileRecord file = repository
            .findFileForUpdate(projectId, resolved.internalFileId())
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        requireVersion(expectedRowVersion, file.rowVersion());
        if (detail == null || detail.access() == null
            || !"ACTIVE".equalsIgnoreCase(detail.access().lifecycleState())) {
            throw resourceNotFound();
        }
        if (!allowModel && "MODEL".equalsIgnoreCase(file.fileKind())) {
            throw zipSourceInvalid();
        }
        FileRevisionRepository.RevisionRecord revision = revisions.requireRevision(
            projectId, file.id(), resolved.internalRevisionId()
        );
        if (!"READY".equalsIgnoreCase(revision.status())) {
            throw zipSourceInvalid();
        }
        return fileTaskItem(
            ordinal, file.id(), revision.id(), normalizedDigest(revision.checksum()),
            revision.sizeBytes(), firstText(relativePath, revision.originalName()),
            targetRelativePath, file.rowVersion()
        );
    }

    private static FileTaskStore.TaskItemInput directoryTaskItem(
        int ordinal,
        LogicalDirectoryRepository.LogicalDirectoryRecord directory,
        String relativePath
    ) {
        return directoryTaskItem(ordinal, directory, relativePath, null);
    }

    private static FileTaskStore.TaskItemInput directoryTaskItem(
        int ordinal,
        LogicalDirectoryRepository.LogicalDirectoryRecord directory,
        String relativePath,
        String targetRelativePath
    ) {
        return new FileTaskStore.TaskItemInput(
            ordinal, FileTaskStore.ResourceType.DIRECTORY, null, directory.id(),
            null, null, null, relativePath, targetRelativePath, directory.rowVersion()
        );
    }

    private static FileTaskStore.TaskItemInput fileTaskItem(
        int ordinal,
        Long fileId,
        Long revisionId,
        String checksum,
        Long sizeBytes,
        String relativePath,
        String targetRelativePath,
        long rowVersion
    ) {
        if (sizeBytes == null || sizeBytes < 0L) {
            throw zipSourceInvalid();
        }
        return new FileTaskStore.TaskItemInput(
            ordinal, FileTaskStore.ResourceType.FILE, fileId, null, revisionId,
            checksum, sizeBytes, relativePath, targetRelativePath, rowVersion
        );
    }

    private UnifiedFileCommandDtos.FileTask fileTask(
        FileTaskApplicationService.TaskView view
    ) {
        FileTaskStore.TaskSnapshot task = view.task();
        int completed = (int) view.items().stream()
            .filter(item -> item.state() == FileTaskStore.ItemState.SUCCEEDED)
            .count();
        int failed = (int) view.items().stream()
            .filter(item -> item.state() == FileTaskStore.ItemState.FAILED)
            .count();
        long totalBytes = view.items().stream()
            .map(FileTaskStore.TaskItemSnapshot::sourceSizeBytes)
            .filter(Objects::nonNull)
            .mapToLong(Long::longValue)
            .sum();
        long completedBytes = view.items().stream()
            .filter(item -> item.state() == FileTaskStore.ItemState.SUCCEEDED)
            .map(FileTaskStore.TaskItemSnapshot::sourceSizeBytes)
            .filter(Objects::nonNull)
            .mapToLong(Long::longValue)
            .sum();
        List<UnifiedFileCommandDtos.FileTaskFailure> failures = view.items().stream()
            .filter(item -> item.state() == FileTaskStore.ItemState.FAILED)
            .map(item -> new UnifiedFileCommandDtos.FileTaskFailure(
                item.ordinal(), item.resourceType().name(), taskResourceId(task, item),
                item.errorCode(), item.errorMessage()
            ))
            .toList();
        return new UnifiedFileCommandDtos.FileTask(
            String.valueOf(task.projectId()), task.taskUuid().toString(),
            task.taskType().name(), task.state().name(), view.items().size(),
            completed, failed, totalBytes, completedBytes,
            task.state() == FileTaskStore.TaskState.PENDING
                || task.state() == FileTaskStore.TaskState.RUNNING,
            iso(task.expiresAt()), task.rowVersion(), task.actionCode(),
            view.items().stream().map(item -> new UnifiedFileCommandDtos.BatchCommandItemResult(
                item.ordinal(), item.resourceType().name(), taskResourceId(task, item),
                item.state().name(), item.errorCode(), item.errorMessage(),
                taskCommandResult(task, item)
            )).toList(), failures
        );
    }

    private UnifiedFileCommandDtos.BatchCommandResult batchResult(
        FileTaskApplicationService.TaskView view
    ) {
        FileTaskStore.TaskSnapshot task = view.task();
        return new UnifiedFileCommandDtos.BatchCommandResult(
            String.valueOf(task.projectId()), task.taskUuid().toString(), task.actionCode(),
            view.items().stream().map(item -> new UnifiedFileCommandDtos.BatchCommandItemResult(
                item.ordinal(), item.resourceType().name(), taskResourceId(task, item),
                item.state().name(), item.errorCode(), item.errorMessage(),
                taskCommandResult(task, item)
            )).toList()
        );
    }

    private UnifiedFileCommandDtos.CommandResult taskCommandResult(
        FileTaskStore.TaskSnapshot task,
        FileTaskStore.TaskItemSnapshot item
    ) {
        if (item.state() != FileTaskStore.ItemState.SUCCEEDED) {
            return null;
        }
        if (task.taskType() == FileTaskStore.TaskType.ZIP) {
            return null;
        }
        FileAction action = task.taskType() == FileTaskStore.TaskType.DIRECTORY_COPY
            ? FileAction.COPY
            : batchFileAction(task.actionCode());
        if (item.resultDirectoryId() != null) {
            if (action == FileAction.TRASH) {
                return new UnifiedFileCommandDtos.CommandResult(
                    String.valueOf(task.projectId()), action, null, null, "RECYCLED"
                );
            }
            return directoryResult(task.projectId(), action, item.resultDirectoryId());
        }
        if (item.resultFileId() != null) {
            if (action == FileAction.TRASH) {
                return new UnifiedFileCommandDtos.CommandResult(
                    String.valueOf(task.projectId()), action, null, null, "RECYCLED"
                );
            }
            UnifiedFileAccessTargetGateway.ResolvedTarget resolved = accessTargets
                .resolveInternal(
                    task.projectId(), item.resultFileId(), item.resultRevisionId()
                );
            if (resolved == null) {
                throw resourceNotFound();
            }
            String resultFileId = resolved.fileId();
            return fileResult(task.projectId(), action, resultFileId);
        }
        return null;
    }

    private String taskResourceId(
        FileTaskStore.TaskSnapshot task,
        FileTaskStore.TaskItemSnapshot item
    ) {
        try {
            if (item.resourceType() == FileTaskStore.ResourceType.DIRECTORY) {
                return directories.uploadDirectoryHandle(task.projectId(), item.sourceDirectoryId());
            }
            return accessTargets.resolveInternal(
                task.projectId(), item.sourceFileId(), item.sourceRevisionId()
            ).fileId();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static UUID taskUuid(String taskId) {
        try {
            return UUID.fromString(taskId);
        } catch (RuntimeException exception) {
            throw resourceNotFound();
        }
    }

    private static String normalizeBatchAction(String action) {
        String normalized = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("MOVE", "COPY", "TRASH").contains(normalized)) {
            throw invalidContext();
        }
        return normalized;
    }

    private static FileAction batchFileAction(String action) {
        return switch (normalizeBatchAction(action)) {
            case "MOVE" -> FileAction.MOVE;
            case "COPY" -> FileAction.COPY;
            case "TRASH" -> FileAction.TRASH;
            default -> throw invalidContext();
        };
    }

    private static void requireTaskQuota(List<?> items) {
        if (items.size() > TASK_ITEM_LIMIT) {
            throw new BusinessException(
                "FILE_TASK_QUOTA_EXCEEDED", "单次文件任务包含的项目过多",
                HttpStatus.PAYLOAD_TOO_LARGE
            );
        }
    }

    private static void requireZipQuota(List<FileTaskStore.TaskItemInput> items) {
        requireTaskQuota(items);
        long bytes = 0L;
        try {
            for (FileTaskStore.TaskItemInput item : items) {
                if (item.sourceSizeBytes() != null) {
                    bytes = Math.addExact(bytes, item.sourceSizeBytes());
                }
            }
        } catch (ArithmeticException exception) {
            throw new BusinessException(
                "FILE_TASK_QUOTA_EXCEEDED", "压缩任务总大小超出限制",
                HttpStatus.PAYLOAD_TOO_LARGE
            );
        }
        if (bytes > ZIP_SIZE_LIMIT_BYTES) {
            throw new BusinessException(
                "FILE_TASK_QUOTA_EXCEEDED", "压缩任务总大小不能超过 20 GiB",
                HttpStatus.PAYLOAD_TOO_LARGE
            );
        }
    }

    private static boolean sameOrChild(String candidate, String ancestor) {
        String child = normalizePath(candidate);
        String parent = normalizePath(ancestor);
        return parent.isBlank() || child.equals(parent) || child.startsWith(parent + "/");
    }

    private static String normalizePath(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\\', '/').replaceAll("^/+|/+$", "");
    }

    private static String normalizedDigest(String value) {
        if (value == null) {
            throw zipSourceInvalid();
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256:")) {
            normalized = normalized.substring("sha256:".length());
        }
        if (!normalized.matches("[0-9a-f]{64}")) {
            throw zipSourceInvalid();
        }
        return normalized;
    }

    private static String firstText(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    private static Long firstLong(Long first, Long second) {
        return first != null ? first : second;
    }

    private static ByteRange parseRange(String rangeHeader, long totalLength) {
        if (totalLength <= 0L || rangeHeader == null || rangeHeader.isBlank()) {
            return new ByteRange(0L, totalLength);
        }
        if (!rangeHeader.startsWith("bytes=") || rangeHeader.contains(",")) {
            throw rangeNotSatisfiable();
        }
        String value = rangeHeader.substring("bytes=".length()).trim();
        try {
            long start;
            long end;
            if (value.startsWith("-")) {
                long suffix = Long.parseLong(value.substring(1));
                if (suffix <= 0L) {
                    throw rangeNotSatisfiable();
                }
                start = Math.max(0L, totalLength - suffix);
                end = totalLength - 1L;
            } else {
                String[] parts = value.split("-", 2);
                start = Long.parseLong(parts[0]);
                end = parts.length == 2 && !parts[1].isBlank()
                    ? Math.min(Long.parseLong(parts[1]), totalLength - 1L)
                    : totalLength - 1L;
            }
            if (start < 0L || start >= totalLength || end < start) {
                throw rangeNotSatisfiable();
            }
            return new ByteRange(start, end - start + 1L);
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw rangeNotSatisfiable();
        }
    }

    private DirectoryTarget requireDirectory(Long projectId, String handle, Long expectedVersion) {
        Long directoryId;
        boolean healedLegacyMode = false;
        try {
            directoryId = directories.requireUploadDirectoryId(projectId, handle);
        } catch (BusinessException exception) {
            int repaired = directories.repairLegacyObjectPrimaryDirectories(projectId);
            if (repaired <= 0) {
                throw resourceNotFound();
            }
            try {
                directoryId = directories.requireUploadDirectoryId(projectId, handle);
                healedLegacyMode = true;
            } catch (BusinessException retryException) {
                throw resourceNotFound();
            }
        }
        directories.lockDirectory(projectId, directoryId);
        LogicalDirectoryRepository.LogicalDirectoryRecord record = directories
            .findById(projectId, directoryId)
            .filter(LogicalDirectoryRepository.LogicalDirectoryRecord::active)
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        if (!(healedLegacyMode && expectedVersion != null && expectedVersion >= 0
            && record.rowVersion() == expectedVersion + 1)) {
            requireVersion(expectedVersion, record.rowVersion());
        }
        return new DirectoryTarget(handle, record);
    }

    private FileTarget requireFile(Long projectId, String fileId, Long expectedVersion) {
        UnifiedFileDtos.FileDetail detail = fileQueries.detail(projectId, fileId);
        if (detail == null || detail.access() == null
            || !"OBJECT_STORED".equals(detail.access().storageState())) {
            throw notObjectified();
        }
        UnifiedFileAccessTargetGateway.ResolvedTarget resolved = accessTargets
            .resolveCurrent(projectId, fileId);
        ControlledNasRepository.FileRecord record = repository
            .findFileForUpdate(projectId, resolved.internalFileId())
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        if (!Objects.equals(record.currentRevisionId(), resolved.internalRevisionId())
            || !record.objectStored()) {
            throw revisionConflict();
        }
        requireVersion(expectedVersion, record.rowVersion());
        return new FileTarget(detail, resolved, record);
    }

    private FileTarget requireVersionableFile(
        Long projectId,
        String fileId,
        Long expectedVersion
    ) {
        UnifiedFileAccessTargetGateway.ResolvedTarget resolved = accessTargets
            .resolveCurrent(projectId, fileId);
        ControlledNasRepository.FileRecord record = repository
            .findFileForUpdate(projectId, resolved.internalFileId())
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        requireVersionableFile(projectId, record);
        UnifiedFileDtos.FileDetail detail = fileQueries.detail(projectId, fileId);
        if (detail == null || detail.access() == null
            || !"OBJECT_STORED".equals(detail.access().storageState())) {
            throw notObjectified();
        }
        if (!Objects.equals(record.currentRevisionId(), resolved.internalRevisionId())
            || !record.objectStored()) {
            throw revisionConflict();
        }
        requireVersion(expectedVersion, record.rowVersion());
        return new FileTarget(detail, resolved, record);
    }

    private UnifiedFileCommandDtos.CommandResult directoryResult(
        Long projectId,
        FileAction action,
        Long directoryId
    ) {
        LogicalDirectoryRepository.LogicalDirectoryRecord directory = directories
            .findById(projectId, directoryId)
            .filter(LogicalDirectoryRepository.LogicalDirectoryRecord::active)
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::resourceNotFound);
        String directoryHandle = directories.uploadDirectoryHandle(projectId, directory.id());
        String parentHandle = directory.parentId() == null
            ? null
            : directories.uploadDirectoryHandle(projectId, directory.parentId());
        UnifiedFileDtos.ResourceAccess access = new UnifiedFileDtos.ResourceAccess(
            String.valueOf(projectId),
            new UnifiedFileDtos.ResourceIdentity(
                directoryHandle, parentHandle, null, null, null, null, null, null
            ),
            "DIRECTORY", "ACTIVE", "NOT_APPLICABLE", FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.VIEW), directory.rowVersion()
        );
        return new UnifiedFileCommandDtos.CommandResult(
            String.valueOf(projectId), action, access, directory.displayName(), "ACTIVE"
        );
    }

    private UnifiedFileCommandDtos.CommandResult fileResult(
        Long projectId,
        FileAction action,
        String fileId
    ) {
        UnifiedFileDtos.FileDetail detail = fileQueries.detail(projectId, fileId);
        if (detail == null || detail.access() == null) {
            throw resourceNotFound();
        }
        return new UnifiedFileCommandDtos.CommandResult(
            String.valueOf(projectId), action, detail.access(), detail.name(), "ACTIVE"
        );
    }

    private UnifiedFileCommandDtos.CommandResult trashedResult(
        Long projectId,
        FileAction action,
        String directoryId,
        String fileId,
        ControlledNasDtos.NasOperationResponse operation
    ) {
        if (operation.quarantineRecordId() == null) {
            throw resourceNotFound();
        }
        String namespace = directories.requireWorkspaceNamespace(projectId);
        ControlledNasRepository.QuarantineRecord record = repository
            .findQuarantineRecord(projectId, operation.quarantineRecordId())
            .orElseThrow(DataHubUnifiedFileCommandGatewayAdapter::trashNotFound);
        String trashEntryId = codec.trashHandle(namespace, record.id());
        UnifiedFileDtos.ResourceAccess access = new UnifiedFileDtos.ResourceAccess(
            String.valueOf(projectId),
            new UnifiedFileDtos.ResourceIdentity(
                directoryId, null, fileId, null, trashEntryId, null, null, null
            ),
            record.targetType(), "RECYCLED", "OBJECT_STORED",
            FileAvailabilityReason.RECYCLED, Set.of(), record.rowVersion()
        );
        return new UnifiedFileCommandDtos.CommandResult(
            String.valueOf(projectId), action, access, record.displayName(), "RECYCLED"
        );
    }

    private UnifiedFileCommandDtos.UploadSession uploadSession(
        ResumableUploadFacade.UploadSessionView view
    ) {
        return new UnifiedFileCommandDtos.UploadSession(
            view.sessionId(), view.projectId(), view.state(), iso(view.expiresAt()),
            view.entries().stream().map(this::uploadEntry).toList()
        );
    }

    private UnifiedFileCommandDtos.UploadEntry uploadEntry(
        ResumableUploadFacade.UploadEntryView entry
    ) {
        return new UnifiedFileCommandDtos.UploadEntry(
            entry.entryOrdinal(), entry.requestedRelativePath(), entry.originalName(),
            entry.contentType(), entry.state(), entry.sizeBytes(), entry.chunkSizeBytes(),
            entry.partCount(), entry.receivedPartNumbers(), entry.targetDirectoryId()
        );
    }

    private int decodeCursor(String namespace, String cursor) {
        try {
            return codec.cursorOffset(namespace, TRASH_CURSOR_CONTEXT, cursor);
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
    }

    private void recordFileChange(
        Long userId,
        Long projectId,
        Long fileId,
        String action,
        Long expectedRowVersion
    ) {
        changes.recordCommandChange(
            userId, projectId, "FILE", fileId,
            "trash".equals(action) ? "file.removed" : "file.updated",
            "file-" + action + ":" + fileId + ":" + expectedRowVersion
        );
    }

    private void recordDirectoryChange(
        Long userId,
        Long projectId,
        Long directoryId,
        String action,
        Long expectedRowVersion
    ) {
        changes.recordCommandChange(
            userId, projectId, "DIRECTORY", directoryId, "directory.changed",
            "dir-" + action + ":" + directoryId + ":" + expectedRowVersion
        );
    }

    private String trashDigest(String handle) {
        try {
            return codec.trashDigest(handle);
        } catch (IllegalArgumentException exception) {
            throw invalidContext();
        }
    }

    private static void requireVersion(Long expected, long actual) {
        if (expected == null || expected < 0) {
            throw invalidContext();
        }
        if (expected != actual) {
            throw concurrentModification();
        }
    }

    private static void requireOrdinaryUpload(
        UnifiedFileCommandDtos.PrepareUploadEntry entry
    ) {
        String name = entry.originalName() == null
            ? ""
            : entry.originalName().trim().toLowerCase(Locale.ROOT);
        String contentType = entry.contentType() == null
            ? ""
            : entry.contentType().trim().toLowerCase(Locale.ROOT);
        if (isModelUpload(name, contentType)) {
            throw new BusinessException(
                "FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT",
                "模型文件必须通过模型版本上传并绑定明确的模型身份",
                HttpStatus.UNPROCESSABLE_ENTITY
            );
        }
    }

    private void requireVersionableFile(
        Long projectId,
        ControlledNasRepository.FileRecord file
    ) {
        if (isTemporaryProjectModelFile(projectId, file)) {
            return;
        }
        requireOrdinaryVersionFile(file);
    }

    private boolean isTemporaryProjectModelFile(
        Long projectId,
        ControlledNasRepository.FileRecord file
    ) {
        if (file == null || temporaryModelUploads == null || !temporaryModelUploads.isTemporary(projectId)) {
            return false;
        }
        if (!"MODEL".equalsIgnoreCase(file.fileKind())
            && !isModelUpload(file.originalName(), file.mimeType())) {
            return false;
        }
        String extension = TemporaryModelUploadPolicy.extension(file.originalName());
        return "ifc".equals(extension) || "obj".equals(extension);
    }

    private static void requireOrdinaryVersionFile(
        ControlledNasRepository.FileRecord file
    ) {
        if (file == null
            || "MODEL".equalsIgnoreCase(file.fileKind())
            || isModelUpload(file.originalName(), file.mimeType())) {
            throw modelVersionUploadRequired();
        }
    }

    private static boolean isModelUpload(String name, String contentType) {
        String normalizedName = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        String normalizedContentType = contentType == null
            ? ""
            : contentType.trim().toLowerCase(Locale.ROOT);
        return normalizedName.endsWith(".ifc")
            || normalizedName.endsWith(".rvt")
            || normalizedName.endsWith(".nwd")
            || normalizedName.endsWith(".nwc")
            || normalizedName.endsWith(".glb")
            || normalizedName.endsWith(".gltf")
            || normalizedName.endsWith(".obj")
            || normalizedName.endsWith(".fbx")
            || normalizedName.endsWith(".stl")
            || normalizedContentType.equals("application/ifc")
            || normalizedContentType.equals("application/x-step")
            || normalizedContentType.equals("application/x-rvt")
            || normalizedContentType.equals("application/vnd.autodesk.revit")
            || normalizedContentType.equals("application/vnd.autodesk.navisworks")
            || normalizedContentType.equals("model/gltf-binary")
            || normalizedContentType.equals("model/gltf+json")
            || normalizedContentType.equals("model/obj")
            || normalizedContentType.equals("model/fbx")
            || normalizedContentType.equals("model/stl");
    }

    private static <T> T translate(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (BusinessException exception) {
            throw translated(exception);
        }
    }

    private static BusinessException translated(BusinessException exception) {
        String code = exception.getCode();
        if (code == null) {
            return exception;
        }
        if (code.equals("FILE_REVISION_ROW_VERSION_STALE")) {
            return concurrentModification();
        }
        if (code.endsWith("_EXISTS") || code.contains("NAME_CONFLICT")) {
            return new BusinessException(
                "FILE_TARGET_NAME_CONFLICT", "目标目录存在同名资源", HttpStatus.CONFLICT
            );
        }
        if (code.contains("MOVE_INTO_SELF")) {
            return new BusinessException(
                "FILE_DIRECTORY_CYCLE", "不能把目录移动到自身或子目录", HttpStatus.CONFLICT
            );
        }
        if (code.contains("QUARANTINE_NOT_FOUND")) {
            return trashNotFound();
        }
        if (code.contains("CONFLICT_ACTION_INVALID")) {
            return new BusinessException(
                "FILE_UPLOAD_CONFLICT_DECISION_INVALID", "上传冲突处理方式无效",
                HttpStatus.BAD_REQUEST
            );
        }
        if (code.contains("IDEMPOTENCY_CONFLICT")) {
            return new BusinessException(
                "FILE_IDEMPOTENCY_CONFLICT", "相同请求标识已用于其他操作",
                HttpStatus.CONFLICT
            );
        }
        if (code.contains("UPLOAD_SESSION") && code.contains("NOT_FOUND")) {
            return new BusinessException(
                "FILE_UPLOAD_SESSION_NOT_FOUND", "上传会话不存在或已无权访问",
                HttpStatus.NOT_FOUND
            );
        }
        if (code.contains("UPLOAD_SESSION") || code.equals("UPLOAD_ENTRY_CHANGED")) {
            return new BusinessException(
                "FILE_UPLOAD_SESSION_STATE_INVALID", "上传会话状态已变化，请刷新后重试",
                exception.getStatus()
            );
        }
        if (code.contains("UPLOAD_PART")) {
            return new BusinessException(
                "FILE_UPLOAD_PART_INVALID", "上传分片无效，请重试", exception.getStatus()
            );
        }
        if (code.contains("MALWARE") || code.contains("SCAN_REJECT")) {
            return new BusinessException(
                "FILE_SCAN_REJECTED", "文件未通过安全扫描", exception.getStatus()
            );
        }
        return exception;
    }

    private static String iso(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static BusinessException invalidContext() {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID", "文件操作上下文无效，请刷新后重试",
            HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "FILE_RESOURCE_NOT_FOUND", "目标资源不存在或已无权访问", HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException zipNotReady() {
        return new BusinessException(
            "FILE_ZIP_NOT_READY", "ZIP 文件仍在准备或已经失效", HttpStatus.CONFLICT
        );
    }

    private static BusinessException trashNotFound() {
        return new BusinessException(
            "FILE_TRASH_ENTRY_NOT_FOUND", "回收站记录不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException concurrentModification() {
        return new BusinessException(
            "FILE_CONCURRENT_MODIFICATION", "资源已被其他操作更新，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException revisionConflict() {
        return new BusinessException(
            "FILE_REVISION_CONFLICT", "文件版本已变化，请刷新后重试", HttpStatus.CONFLICT
        );
    }

    private static BusinessException notObjectified() {
        return new BusinessException(
            "FILE_NOT_OBJECTIFIED", "文件尚未形成可管理的对象版本", HttpStatus.PRECONDITION_FAILED
        );
    }

    private static FileDirectoryIdentityMode identityMode(String fileId) {
        if (fileId != null && fileId.startsWith("cfh_")) {
            return FileDirectoryIdentityMode.CANONICAL;
        }
        if (fileId != null && fileId.startsWith("lfh_")) {
            return FileDirectoryIdentityMode.LEGACY_HYBRID;
        }
        throw invalidContext();
    }

    private static BusinessException modelVersionUploadRequired() {
        return new BusinessException(
            "FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT",
            "模型文件必须通过模型版本上传并绑定明确的模型身份",
            HttpStatus.UNPROCESSABLE_ENTITY
        );
    }

    private static BusinessException directoryCycle() {
        return new BusinessException(
            "FILE_DIRECTORY_CYCLE",
            "不能把目录复制或移动到自身或子目录",
            HttpStatus.CONFLICT
        );
    }

    private static BusinessException zipSourceInvalid() {
        return new BusinessException(
            "FILE_ZIP_SOURCE_INVALID",
            "所选文件没有可固定的普通文件版本",
            HttpStatus.PRECONDITION_FAILED
        );
    }

    private static BusinessException rangeNotSatisfiable() {
        return new BusinessException(
            "FILE_ZIP_RANGE_NOT_SATISFIABLE",
            "ZIP 下载分段范围无效",
            HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE
        );
    }

    private record DirectoryTarget(
        String handle,
        LogicalDirectoryRepository.LogicalDirectoryRecord record
    ) {
    }

    private record FileTarget(
        UnifiedFileDtos.FileDetail detail,
        UnifiedFileAccessTargetGateway.ResolvedTarget resolved,
        ControlledNasRepository.FileRecord record
    ) {
    }

    private record ByteRange(long offset, long length) {
    }
}
