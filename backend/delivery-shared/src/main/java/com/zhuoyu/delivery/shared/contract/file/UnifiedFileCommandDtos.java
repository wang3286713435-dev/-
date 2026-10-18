package com.zhuoyu.delivery.shared.contract.file;

import java.util.List;

/**
 * Shared command wire contract for DataHub-backed file management surfaces.
 * Every identifier is opaque; physical storage and database coordinates stay server-side.
 */
public final class UnifiedFileCommandDtos {

    private UnifiedFileCommandDtos() {
    }

    public record CreateDirectoryRequest(
        String parentDirectoryId,
        String name,
        Long expectedParentRowVersion
    ) {
    }

    public record RenameRequest(String name, Long expectedRowVersion) {
    }

    public record MoveRequest(
        String targetDirectoryId,
        Long expectedRowVersion,
        Long expectedTargetRowVersion
    ) {
    }

    public record CopyFileRequest(
        String targetDirectoryId,
        String targetName,
        Long expectedSourceRowVersion,
        Long expectedTargetRowVersion
    ) {
    }

    public record TrashRequest(String reason, Long expectedRowVersion) {
    }

    public record RestoreRequest(Long expectedRowVersion) {
    }

    public record CommandResult(
        String projectId,
        FileAction action,
        UnifiedFileDtos.ResourceAccess resource,
        String name,
        String state
    ) {
    }

    public record TrashEntry(
        String trashEntryId,
        String targetType,
        String displayName,
        String state,
        String reason,
        String expiresAt,
        String createdAt,
        Long rowVersion
    ) {
    }

    public record TrashPage(
        List<TrashEntry> items,
        String nextCursor,
        boolean hasMore
    ) {
    }

    public record PrepareUploadRequest(List<PrepareUploadEntry> entries) {
    }

    public record PrepareUploadEntry(
        String targetDirectoryId,
        Long expectedTargetRowVersion,
        String requestedRelativePath,
        String originalName,
        String contentType,
        long declaredSizeBytes,
        String declaredChecksum
    ) {
    }

    public record UploadSession(
        String sessionId,
        String projectId,
        String state,
        String expiresAt,
        List<UploadEntry> entries
    ) {
    }

    public record UploadEntry(
        int entryOrdinal,
        String requestedRelativePath,
        String originalName,
        String contentType,
        String state,
        long sizeBytes,
        long chunkSizeBytes,
        int partCount,
        List<Integer> receivedPartNumbers,
        String targetDirectoryId
    ) {
    }

    public record UploadPart(
        int partNumber,
        long receivedBytes,
        boolean idempotent,
        String state
    ) {
    }

    public record ConflictDecisionRequest(String action) {
    }

    public record ProjectChange(
        String cursor,
        String eventType,
        String resourceType,
        String occurredAt
    ) {
    }

    public record ProjectChanges(
        List<ProjectChange> items,
        String nextCursor,
        String cursorExpiresAt,
        boolean hasMore,
        boolean requiresFullRefresh
    ) {
    }

    public record FileVersion(
        String revisionId,
        int revisionNumber,
        String versionLabel,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum,
        String status,
        String uploadedAt,
        String processedAt,
        boolean current
    ) {
    }

    public record FileVersionPage(
        String projectId,
        String fileId,
        String currentRevisionId,
        Long fileRowVersion,
        List<FileVersion> items
    ) {
    }

    public record PrepareVersionUploadRequest(
        Long expectedFileRowVersion,
        String contentType,
        long declaredSizeBytes,
        String declaredChecksum
    ) {
    }

    public record SwitchCurrentVersionRequest(Long expectedFileRowVersion) {
    }

    public record DirectoryCopyRequest(
        String targetDirectoryId,
        String targetName,
        Long expectedSourceRowVersion,
        Long expectedTargetRowVersion
    ) {
    }

    public record BatchCommandRequest(
        String action,
        String targetDirectoryId,
        Long expectedTargetRowVersion,
        List<BatchCommandItem> items
    ) {
    }

    public record BatchCommandItem(
        String resourceType,
        String resourceId,
        String targetName,
        Long expectedRowVersion
    ) {
    }

    public record BatchCommandResult(
        String projectId,
        String taskId,
        String action,
        List<BatchCommandItemResult> items
    ) {
    }

    public record BatchCommandItemResult(
        int itemOrdinal,
        String resourceType,
        String resourceId,
        String state,
        String errorCode,
        String message,
        CommandResult result
    ) {
    }

    public record ZipPrepareRequest(List<ZipSelection> selections) {
    }

    public record CancelTaskRequest(Long expectedRowVersion) {
    }

    public record ZipSelection(
        String resourceType,
        String resourceId,
        String revisionId,
        Long expectedRowVersion
    ) {
    }

    public record FileTask(
        String projectId,
        String taskId,
        String taskType,
        String state,
        int totalItems,
        int completedItems,
        int failedItems,
        long totalBytes,
        long completedBytes,
        boolean cancellable,
        String expiresAt,
        Long rowVersion,
        String action,
        List<BatchCommandItemResult> items,
        List<FileTaskFailure> failures
    ) {
    }

    public record FileTaskFailure(
        int itemOrdinal,
        String resourceType,
        String resourceId,
        String errorCode,
        String message
    ) {
    }

    public record ZipDownloadTicket(
        String projectId,
        String zipTaskId,
        String contentPath,
        String expiresAt,
        boolean rangeSupported
    ) {
    }
}
