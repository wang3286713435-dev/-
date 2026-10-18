package com.zhuoyu.delivery.datasteward.filetask;

import java.util.List;
import java.util.UUID;

@FunctionalInterface
public interface ZipTaskGenerationPort {

    ZipOutput generate(
        FileTaskExecutionControl control,
        List<FileTaskStore.TaskItemSnapshot> items
    );

    record ZipOutput(
        UUID artifactUuid,
        long storageObjectId,
        Long objectVersionId,
        String checksum,
        long sizeBytes
    ) {

        public ZipOutput {
            if (artifactUuid == null) {
                throw new NullPointerException("artifactUuid");
            }
            if (storageObjectId <= 0L || (objectVersionId != null && objectVersionId <= 0L)) {
                throw new IllegalArgumentException("artifact object ids must be positive");
            }
            if (checksum == null || !checksum.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("checksum must be a lowercase SHA-256 digest");
            }
            if (sizeBytes < 0L) {
                throw new IllegalArgumentException("sizeBytes must not be negative");
            }
        }
    }
}
