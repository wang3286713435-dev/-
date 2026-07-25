package com.zhuoyu.delivery.datasteward.fieldupload;

import java.time.Instant;

public final class FieldUploadDtos {

    private FieldUploadDtos() {
    }

    public enum UploadState {
        UPLOADING,
        SCANNING,
        AVAILABLE,
        REJECTED
    }

    public record FieldUploadResponse(
        Long uploadId,
        Long projectId,
        Long fileId,
        UploadState state,
        String originalName,
        String safeName,
        String contentType,
        Long sizeBytes,
        String note,
        String directoryKey,
        String directoryName,
        Long changeCursor,
        String errorCode,
        String message,
        Instant createdAt,
        Instant updatedAt
    ) {
    }
}
