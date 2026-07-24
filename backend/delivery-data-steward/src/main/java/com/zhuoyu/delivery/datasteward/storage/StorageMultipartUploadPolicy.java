package com.zhuoyu.delivery.datasteward.storage;

import io.minio.MinioClient;
import io.minio.ObjectWriteArgs;
import io.minio.PutObjectArgs;
import java.io.InputStream;

final class StorageMultipartUploadPolicy {

    private static final long DEFAULT_PART_SIZE_BYTES = 64L * 1024L * 1024L;

    PutObjectArgs putObjectArgs(
        String bucket,
        String objectKey,
        String contentType,
        InputStream inputStream,
        long objectSize
    ) {
        return PutObjectArgs.builder()
            .bucket(bucket)
            .object(objectKey)
            .contentType(contentType)
            .stream(inputStream, objectSize, partSizeFor(objectSize))
            .build();
    }

    void upload(
        MinioClient client,
        String bucket,
        String objectKey,
        String contentType,
        InputStream inputStream,
        long objectSize
    ) throws Exception {
        client.putObject(putObjectArgs(bucket, objectKey, contentType, inputStream, objectSize));
    }

    private long partSizeFor(long objectSize) {
        if (objectSize <= DEFAULT_PART_SIZE_BYTES) {
            return -1L;
        }
        long minimumPartSize = (objectSize + ObjectWriteArgs.MAX_MULTIPART_COUNT - 1L)
            / ObjectWriteArgs.MAX_MULTIPART_COUNT;
        long roundedMinimum = roundUp(minimumPartSize, ObjectWriteArgs.MIN_MULTIPART_SIZE);
        return Math.max(DEFAULT_PART_SIZE_BYTES, roundedMinimum);
    }

    private long roundUp(long value, long multiple) {
        return ((value + multiple - 1L) / multiple) * multiple;
    }
}
