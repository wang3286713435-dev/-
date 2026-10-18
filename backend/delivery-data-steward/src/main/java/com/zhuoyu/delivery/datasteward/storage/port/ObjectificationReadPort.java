package com.zhuoyu.delivery.datasteward.storage.port;

import java.io.InputStream;
import java.time.Instant;

/**
 * Read-only access to an immutable objectified file version.
 *
 * <p>The contract intentionally exposes no physical storage location. Every read
 * requires the same short-lived {@link ExactSourceGrant}; there is no ungranted
 * overload that can fall back to an active pointer or latest version.</p>
 */
public interface ObjectificationReadPort {

    long MAX_RANGE_BYTES = 64L * 1024L * 1024L;

    ObjectifiedSource describe(ExactSourceGrant grant);

    ObjectRange openRange(
        ExactSourceGrant grant,
        long offset,
        long length
    );

    record ObjectifiedSource(
        long projectId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String checksum,
        long sizeBytes,
        String contentType,
        String sourceFormat,
        Instant lastVerifiedAt
    ) {
    }

    record ObjectRange(
        InputStream inputStream,
        long projectId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        long totalSizeBytes,
        long offset,
        long length,
        String contentType,
        String sourceFormat,
        String checksum
    ) implements AutoCloseable {

        @Override
        public void close() throws Exception {
            inputStream.close();
        }
    }
}
