package com.zhuoyu.delivery.datasteward.thumbnail;

import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import java.time.Instant;

public record FileThumbnailTarget(
    Long projectId,
    Long fileId,
    Long revisionId,
    Long sourceObjectVersionId,
    Long thumbnailStorageObjectId,
    FileThumbnailSource source,
    Long sourceReferenceId,
    String contentType,
    String checksum,
    Long sizeBytes,
    Integer width,
    Integer height,
    Instant updatedAt
) {
}
