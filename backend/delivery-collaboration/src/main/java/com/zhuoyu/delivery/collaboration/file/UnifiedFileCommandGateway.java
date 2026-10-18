package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import java.io.InputStream;
import org.springframework.core.io.Resource;

public interface UnifiedFileCommandGateway {

    UnifiedFileCommandDtos.CommandResult createDirectory(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.CreateDirectoryRequest request
    );

    UnifiedFileCommandDtos.CommandResult renameDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        UnifiedFileCommandDtos.RenameRequest request
    );

    UnifiedFileCommandDtos.CommandResult moveDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        UnifiedFileCommandDtos.MoveRequest request
    );

    UnifiedFileCommandDtos.CommandResult trashDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        UnifiedFileCommandDtos.TrashRequest request
    );

    UnifiedFileCommandDtos.CommandResult renameFile(
        Long userId,
        Long projectId,
        String fileId,
        UnifiedFileCommandDtos.RenameRequest request
    );

    UnifiedFileCommandDtos.CommandResult moveFile(
        Long userId,
        Long projectId,
        String fileId,
        UnifiedFileCommandDtos.MoveRequest request
    );

    UnifiedFileCommandDtos.CommandResult copyFile(
        Long userId,
        Long projectId,
        String fileId,
        String idempotencyKey,
        UnifiedFileCommandDtos.CopyFileRequest request
    );

    UnifiedFileCommandDtos.CommandResult trashFile(
        Long userId,
        Long projectId,
        String fileId,
        UnifiedFileCommandDtos.TrashRequest request
    );

    UnifiedFileCommandDtos.TrashPage trash(
        Long userId,
        Long projectId,
        String cursor,
        int limit
    );

    UnifiedFileCommandDtos.CommandResult restore(
        Long userId,
        Long projectId,
        String trashEntryId,
        UnifiedFileCommandDtos.RestoreRequest request
    );

    UnifiedFileCommandDtos.UploadSession prepareUpload(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.PrepareUploadRequest request
    );

    UnifiedFileCommandDtos.UploadPart storeUploadPart(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal,
        int partNumber,
        String checksum,
        String contentType,
        long contentLength,
        InputStream content
    );

    UnifiedFileCommandDtos.UploadSession uploadSession(
        Long userId,
        Long projectId,
        String sessionId
    );

    UnifiedFileCommandDtos.UploadEntry finalizeUploadEntry(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal
    );

    UnifiedFileCommandDtos.UploadEntry resolveUploadConflict(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal,
        UnifiedFileCommandDtos.ConflictDecisionRequest request
    );

    UnifiedFileCommandDtos.UploadSession changeUploadState(
        Long userId,
        Long projectId,
        String sessionId,
        String action
    );

    UnifiedFileCommandDtos.ProjectChanges changes(
        Long userId,
        Long projectId,
        String afterCursor,
        int limit
    );

    UnifiedFileCommandDtos.FileVersionPage versions(
        Long userId,
        Long projectId,
        String fileId
    );

    UnifiedFileCommandDtos.UploadSession prepareVersionUpload(
        Long userId,
        Long projectId,
        String fileId,
        String idempotencyKey,
        UnifiedFileCommandDtos.PrepareVersionUploadRequest request
    );

    UnifiedFileCommandDtos.CommandResult switchCurrentVersion(
        Long userId,
        Long projectId,
        String fileId,
        String revisionId,
        UnifiedFileCommandDtos.SwitchCurrentVersionRequest request
    );

    UnifiedFileCommandDtos.FileTask copyDirectory(
        Long userId,
        Long projectId,
        String directoryId,
        String idempotencyKey,
        UnifiedFileCommandDtos.DirectoryCopyRequest request
    );

    UnifiedFileCommandDtos.BatchCommandResult batch(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.BatchCommandRequest request
    );

    UnifiedFileCommandDtos.FileTask prepareZip(
        Long userId,
        Long projectId,
        String idempotencyKey,
        UnifiedFileCommandDtos.ZipPrepareRequest request
    );

    UnifiedFileCommandDtos.FileTask task(
        Long userId,
        Long projectId,
        String taskId
    );

    FileAction requiredActionForTask(
        Long userId,
        Long projectId,
        String taskId
    );

    UnifiedFileCommandDtos.FileTask cancelTask(
        Long userId,
        Long projectId,
        String taskId,
        UnifiedFileCommandDtos.CancelTaskRequest request
    );

    UnifiedFileCommandDtos.ZipDownloadTicket zipDownloadTicket(
        Long userId,
        Long projectId,
        String taskId
    );

    ZipContent openZipContent(
        Long userId,
        Long projectId,
        String ticket,
        String rangeHeader
    );

    record ZipContent(
        Resource resource,
        String contentType,
        long totalLength,
        long offset,
        long length
    ) {

        public boolean partial() {
            return offset > 0L || length < totalLength;
        }
    }
}
