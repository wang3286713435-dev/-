package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/** Creates and owns one private exact source snapshot for an attempt. */
public interface BimLwV2SourceMaterializationPort {

    String SOURCE_AUDIENCE = "bim-lw-v2-source-materialization";

    MaterializedSource materializeOwned(
        SourceRequest request,
        Path newAttemptRoot,
        BimLwV2AttemptOwnershipProbe ownershipProbe,
        BimLwV2LocalAttemptCleanupPort.Registration cleanupRegistration
    );

    record SourceRequest(
        long attemptId,
        long jobId,
        long leaseEpoch,
        String fencingToken,
        String audience,
        long projectId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String checksum,
        long sizeBytes,
        String mimeType,
        String sourceFormat
    ) {

        public SourceRequest {
            if (attemptId <= 0L
                || jobId <= 0L
                || leaseEpoch <= 0L
                || projectId <= 0L
                || fileId <= 0L
                || revisionId <= 0L
                || sourceRevisionObjectId <= 0L
                || sourceObjectVersionId <= 0L
                || sourceStorageObjectId <= 0L) {
                throw new IllegalArgumentException(
                    "source request ids must be positive"
                );
            }
            checksum = requireText(checksum, "checksum").toLowerCase(
                Locale.ROOT
            );
            fencingToken = requireText(
                fencingToken,
                "fencingToken"
            ).toLowerCase(Locale.ROOT);
            if (!fencingToken.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "fencingToken must be an opaque SHA-256 token"
                );
            }
            sourcePhysicalObjectVersionId = requireText(
                sourcePhysicalObjectVersionId,
                "sourcePhysicalObjectVersionId"
            );
            audience = requireText(audience, "audience")
                .toLowerCase(Locale.ROOT);
            if (!SOURCE_AUDIENCE.equals(audience)) {
                throw new IllegalArgumentException(
                    "source materialization audience is invalid"
                );
            }
            if (sizeBytes <= 0L) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
            mimeType = normalizedMimeType(mimeType);
            sourceFormat = requireText(sourceFormat, "sourceFormat")
                .toUpperCase(Locale.ROOT);
        }

        @Override
        public String toString() {
            return "SourceRequest[<redacted>]";
        }
    }

    interface MaterializedSource extends AutoCloseable {
        Path attemptRoot();

        Path sourcePath();

        LocalSourceIdentity localSourceIdentity();

        /**
         * Deletes the private attempt root. A failure is surfaced so the
         * executor can leave its already-persisted cleanup obligation pending.
         */
        @Override
        void close();
    }

    /** Host-only identity of the final materialized file, never a path hash. */
    record LocalSourceIdentity(
        String fileKey,
        long sizeBytes,
        String checksum
    ) {
        public LocalSourceIdentity {
            fileKey = requireText(fileKey, "fileKey");
            checksum = requireText(checksum, "checksum").toLowerCase(
                Locale.ROOT
            );
            if (
                sizeBytes <= 0L
                    || !checksum.matches("[a-f0-9]{64}")
                    || unsafe(fileKey)
            ) {
                throw new IllegalArgumentException(
                    "local source identity is invalid"
                );
            }
        }

        @Override
        public String toString() {
            return "LocalSourceIdentity[fileKey=<redacted>, sizeBytes="
                + sizeBytes + ", checksum=<redacted>]";
        }
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }

    private static String normalizedMimeType(String value) {
        String safe = requireText(value, "mimeType").toLowerCase(Locale.ROOT);
        int parameters = safe.indexOf(';');
        return parameters < 0 ? safe : safe.substring(0, parameters).trim();
    }

    private static boolean unsafe(String value) {
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0;
    }
}
