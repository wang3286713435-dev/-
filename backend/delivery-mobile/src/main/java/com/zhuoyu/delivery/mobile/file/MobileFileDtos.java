package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.mobile.upload.UploadState;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

public final class MobileFileDtos {

    private MobileFileDtos() {
    }

    public enum AccessAction {
        PREVIEW,
        DOWNLOAD
    }

    public enum OpenMode {
        NATIVE_PREVIEW,
        DIRECT_DOWNLOAD,
        WEB_HIGH_SPEED
    }

    public enum SystemDirectoryKey {
        FIELD_UPLOAD_INBOX
    }

    public record ProjectDirectoryDto(
        String directoryRef,
        String parentDirectoryRef,
        String name,
        SystemDirectoryKey systemKey,
        Instant updatedAt
    ) {
    }

    public record ProjectFileDto(
        Long fileId,
        String directoryRef,
        String fileName,
        String mimeType,
        Long sizeBytes,
        String versionNo,
        UploadState uploadState,
        OpenMode openMode,
        Instant updatedAt
    ) {
    }

    /** Named mobile-safe page. It deliberately contains no catalog storage fields. */
    public record ProjectFilePageDto(
        List<ProjectDirectoryDto> directories,
        List<ProjectFileDto> files,
        String nextCursor,
        boolean hasMore
    ) {
    }

    public record CreateFileAccessTicketRequest(
        @NotNull(message = "访问动作不能为空") AccessAction action
    ) {
    }

    public record FileAccessTicketDto(
        String ticketId,
        AccessAction action,
        OpenMode openMode,
        String accessUrl,
        Instant expiresAt,
        boolean rangeSupported
    ) {
    }
}
