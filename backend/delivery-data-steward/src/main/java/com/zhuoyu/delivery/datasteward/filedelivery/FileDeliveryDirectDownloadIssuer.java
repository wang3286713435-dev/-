package com.zhuoyu.delivery.datasteward.filedelivery;

import java.time.Instant;

/** Issues a short-lived platform-controlled source-file URL. */
@FunctionalInterface
public interface FileDeliveryDirectDownloadIssuer {

    Grant issue(Command command);

    record Command(
        long projectId,
        long fileId,
        long revisionId,
        long objectVersionId,
        String opaqueFileId,
        String opaqueRevisionId,
        long userId,
        String sourceClient,
        String idempotencyKey
    ) {
    }

    record Grant(String downloadUrl, Instant expiresAt, boolean rangeSupported) {
        public Grant {
            if (downloadUrl == null || downloadUrl.isBlank() || expiresAt == null) {
                throw new IllegalArgumentException("direct download grant is incomplete");
            }
        }
    }
}
