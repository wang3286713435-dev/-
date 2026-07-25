package com.zhuoyu.delivery.datasteward.storage.port;

import java.io.InputStream;
import java.time.Instant;

/**
 * Read-only access to an immutable objectified file version.
 *
 * <p>The contract intentionally exposes no physical storage location. Consumers must pin every
 * read to the project, file, object version, and SHA-256 tuple supplied by the authoritative
 * ledger.</p>
 */
public interface ObjectificationReadPort {

    long MAX_RANGE_BYTES = 64L * 1024L * 1024L;

    ObjectifiedSource describe(
        long projectId,
        long fileId,
        long sourceObjectVersionId,
        String expectedChecksum
    );

    ObjectRange openRange(
        long projectId,
        long fileId,
        long sourceObjectVersionId,
        String expectedChecksum,
        long offset,
        long length
    );

    record ObjectifiedSource(
        long projectId,
        long fileId,
        long sourceObjectVersionId,
        String checksum,
        long sizeBytes,
        String contentType,
        String sourceFormat,
        Instant lastVerifiedAt
    ) {
    }

    record ObjectRange(
        InputStream inputStream,
        long totalSizeBytes,
        long offset,
        long length,
        String contentType,
        String checksum
    ) implements AutoCloseable {

        @Override
        public void close() throws Exception {
            inputStream.close();
        }
    }
}
