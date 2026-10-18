package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import java.io.InputStream;
import java.time.Instant;
import java.util.Objects;

/** Process-local bridge around the canonical exact-source grant and Range API. */
public interface BimWorkerExactSourcePort {

    SourceAccess open(ExactSourceGrantClaim claim);

    interface SourceAccess extends AutoCloseable {

        SourceDescription describe();

        SourceRange openRange(long offset, int length);

        @Override
        void close();
    }

    record SourceDescription(
        long attemptId,
        long jobId,
        long leaseEpoch,
        String fencingTokenDigest,
        long sizeBytes,
        String contentSha256,
        String contentType,
        String sourceFormat,
        Instant grantExpiresAt
    ) {
        public SourceDescription {
            if (attemptId <= 0L || jobId <= 0L || leaseEpoch <= 0L) {
                throw new IllegalArgumentException(
                    "source execution identity must be positive"
                );
            }
            if (fencingTokenDigest == null
                || !fencingTokenDigest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "fencingTokenDigest must be SHA-256"
                );
            }
            if (sizeBytes <= 0L) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
            if (contentSha256 == null
                || !contentSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "contentSha256 must be SHA-256"
                );
            }
            contentType = requireText(contentType, "contentType");
            sourceFormat = requireText(sourceFormat, "sourceFormat");
            grantExpiresAt = Objects.requireNonNull(
                grantExpiresAt,
                "grantExpiresAt"
            );
        }
    }

    record SourceRange(
        InputStream inputStream,
        long totalSizeBytes,
        long offset,
        int length,
        String contentType,
        String sourceFormat,
        String contentSha256
    ) implements AutoCloseable {
        public SourceRange {
            inputStream = Objects.requireNonNull(inputStream, "inputStream");
            if (totalSizeBytes <= 0L
                || offset < 0L
                || length <= 0
                || offset > totalSizeBytes - length) {
                throw new IllegalArgumentException(
                    "source Range bounds are invalid"
                );
            }
            contentType = requireText(contentType, "contentType");
            sourceFormat = requireText(sourceFormat, "sourceFormat");
            if (contentSha256 == null
                || !contentSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "contentSha256 must be SHA-256"
                );
            }
        }

        @Override
        public void close() throws Exception {
            inputStream.close();
        }
    }

    private static String requireText(String value, String field) {
        String safe = Objects.requireNonNull(value, field).trim();
        if (safe.isEmpty() || safe.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return safe;
    }
}
