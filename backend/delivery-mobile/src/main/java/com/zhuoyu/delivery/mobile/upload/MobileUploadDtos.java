package com.zhuoyu.delivery.mobile.upload;

import java.time.Instant;

public final class MobileUploadDtos {

    private MobileUploadDtos() {
    }

    public record UploadDto(
        String uploadId,
        Long fileId,
        String fileName,
        UploadState state,
        int progressPercent,
        String rejectionReason,
        Instant createdAt,
        Instant updatedAt
    ) {
    }
}
