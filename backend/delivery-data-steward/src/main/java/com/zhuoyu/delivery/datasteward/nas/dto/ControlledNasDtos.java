package com.zhuoyu.delivery.datasteward.nas.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;

public final class ControlledNasDtos {

    private ControlledNasDtos() {
    }

    public record DirectoryCreateRequest(
        String parentPath,
        @NotBlank(message = "文件夹名称不能为空")
        String name,
        Boolean confirmed
    ) {
    }

    public record DirectoryRenameRequest(
        @NotBlank(message = "请选择文件夹")
        String sourcePath,
        @NotBlank(message = "新名称不能为空")
        String newName,
        Boolean confirmed
    ) {
    }

    public record DirectoryMoveRequest(
        @NotBlank(message = "请选择文件夹")
        String sourcePath,
        String targetDirectory,
        Boolean confirmed
    ) {
    }

    public record DirectoryQuarantineRequest(
        @NotBlank(message = "请选择文件夹")
        String sourcePath,
        String reason,
        Boolean confirmed
    ) {
    }

    public record FileRenameRequest(
        @NotBlank(message = "新名称不能为空")
        String newName,
        Boolean confirmed
    ) {
    }

    public record FileMoveRequest(
        String targetDirectory,
        Boolean confirmed
    ) {
    }

    public record FileCopyRequest(
        String targetDirectory,
        String targetName,
        @NotBlank(message = "复制幂等键不能为空")
        String idempotencyKey,
        Boolean confirmed
    ) {
    }

    public record FileQuarantineRequest(
        String reason,
        Boolean confirmed
    ) {
    }

    public record LogicalDirectoryCreateRequest(
        Long parentDirectoryId,
        @NotBlank(message = "文件夹名称不能为空")
        String name,
        Integer sortOrder,
        Boolean confirmed
    ) {
    }

    public record LogicalDirectoryUpdateRequest(
        String name,
        Long parentDirectoryId,
        Integer sortOrder,
        Boolean confirmed
    ) {
    }

    public record LogicalDirectoryResponse(
        Long directoryId,
        Long projectId,
        Long parentDirectoryId,
        String name,
        String displayPath,
        String pathHint,
        Integer sortOrder,
        String status,
        String directoryMode,
        Boolean root
    ) {
    }

    public record NasWriteTrialConfigRequest(
        Boolean enabled,
        List<String> allowedRelativeRoots,
        List<String> allowedRoleCodes,
        List<Long> allowedUserIds,
        String trialModeNotice
    ) {
    }

    public record NasWriteTrialStatusResponse(
        Long projectId,
        boolean enabled,
        List<String> allowedRelativeRoots,
        List<String> allowedRoleCodes,
        List<Long> allowedUserIds,
        String trialModeNotice,
        String currentUserRoleCode,
        boolean roleAllowed,
        boolean accountAllowed,
        boolean directoryAllowed,
        boolean canWrite,
        String checkedDirectory,
        String disabledReason,
        String traceId,
        Instant updatedAt,
        String writeMode,
        Long logicalDirectoryId,
        boolean objectPrimaryReady,
        boolean canUploadObject,
        boolean canManageObjectFiles,
        boolean canCreateDirectory,
        boolean canRenameDirectory,
        boolean canMoveDirectory,
        boolean canTrashDirectory,
        boolean canRestore
    ) {
    }

    public record ObjectPrimaryCutoverRequest(
        Boolean confirmed,
        Long expectedGeneration
    ) {
    }

    public record ObjectPrimaryCutoverResponse(
        Long projectId,
        String storageMode,
        String workspaceStatus,
        Long cutoverGeneration,
        Boolean legacyReadonlyEnabled,
        Boolean eligible,
        Boolean alreadyCutOver,
        Long totalFileCount,
        Long objectStoredCount,
        Long nasOnlyCount,
        Long repairRequiredCount,
        Long directoryConflictCount,
        Long unmappedFileCount,
        List<String> blockerCodes
    ) {
    }

    public record NasOperationResponse(
        Long operationId,
        Long projectId,
        String operationType,
        String targetType,
        Long targetId,
        Long fileId,
        Long directoryId,
        Long quarantineRecordId,
        String status,
        String displayName,
        String displayPath,
        String pathHint,
        String message,
        String traceId,
        Instant createdAt,
        String assetUuid,
        String checksum,
        String storageStatus,
        String storageProvider,
        Long sizeBytes
    ) {
        public NasOperationResponse(
            Long operationId,
            Long projectId,
            String operationType,
            String targetType,
            Long targetId,
            Long fileId,
            Long directoryId,
            Long quarantineRecordId,
            String status,
            String displayName,
            String displayPath,
            String pathHint,
            String message,
            String traceId,
            Instant createdAt
        ) {
            this(operationId, projectId, operationType, targetType, targetId, fileId, directoryId,
                quarantineRecordId, status, displayName, displayPath, pathHint, message, traceId,
                createdAt, null, null, null, null, null);
        }
    }

    public record NasOperationRecordResponse(
        Long operationId,
        Long projectId,
        String operationType,
        String targetType,
        Long targetId,
        Long fileId,
        Long directoryId,
        Long quarantineRecordId,
        String sourceDisplayPath,
        String targetDisplayPath,
        String status,
        String message,
        String failureReason,
        String traceId,
        Instant createdAt,
        Long createdBy
    ) {
    }

    public record NasQuarantineRecordResponse(
        Long quarantineRecordId,
        Long projectId,
        String targetType,
        Long fileId,
        Long directoryId,
        String originalDisplayPath,
        String displayName,
        String status,
        String reason,
        Instant quarantineUntil,
        Instant createdAt,
        Long createdBy,
        Long restoredBy,
        Instant restoredAt,
        String failureReason,
        Long rowVersion
    ) {
        public NasQuarantineRecordResponse(
            Long quarantineRecordId,
            Long projectId,
            String targetType,
            Long fileId,
            Long directoryId,
            String originalDisplayPath,
            String displayName,
            String status,
            String reason,
            Instant quarantineUntil,
            Instant createdAt,
            Long createdBy,
            Long restoredBy,
            Instant restoredAt,
            String failureReason
        ) {
            this(
                quarantineRecordId, projectId, targetType, fileId, directoryId,
                originalDisplayPath, displayName, status, reason, quarantineUntil,
                createdAt, createdBy, restoredBy, restoredAt, failureReason, null
            );
        }
    }

    public record NasOperationListResponse(
        List<NasOperationRecordResponse> operations
    ) {
    }
}
