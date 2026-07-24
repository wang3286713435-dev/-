package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.minio.MinioClient;
import io.minio.ObjectWriteArgs;
import io.minio.PutObjectArgs;
import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class StorageMultipartUploadPolicyTest {

    private StorageMultipartUploadPolicy policy;

    @BeforeEach
    void setUp() {
        policy = new StorageMultipartUploadPolicy();
    }

    @Test
    void createsStreamingMultipartArgumentsForObjectLargerThanTwoGibibytes() {
        long objectSize = 2L * 1024L * 1024L * 1024L + 1L;

        PutObjectArgs args = policy.putObjectArgs(
            "delivery", "projects/1/files/1/checksum/model.rvt", "application/octet-stream",
            new ByteArrayInputStream(new byte[0]), objectSize);

        assertThat(args.objectSize()).isEqualTo(objectSize);
        assertThat(args.partSize()).isPositive();
        assertThat(args.partCount()).isGreaterThan(1);
    }

    @Test
    void keepsMaximumSdkObjectWithinMultipartPartCountLimit() {
        PutObjectArgs args = policy.putObjectArgs(
            "delivery", "projects/1/files/1/checksum/model.rvt", "application/octet-stream",
            new ByteArrayInputStream(new byte[0]), ObjectWriteArgs.MAX_OBJECT_SIZE);

        assertThat(args.partCount()).isBetween(2, ObjectWriteArgs.MAX_MULTIPART_COUNT);
        assertThat(args.partSize()).isLessThanOrEqualTo(ObjectWriteArgs.MAX_PART_SIZE);
    }

    @Test
    void uploadsLargeObjectThroughExistingMinioClient() throws Exception {
        MinioClient client = mock(MinioClient.class);
        long objectSize = 2L * 1024L * 1024L * 1024L + 1L;

        policy.upload(
            client, "delivery", "projects/1/files/1/checksum/model.rvt", "application/octet-stream",
            new ByteArrayInputStream(new byte[0]), objectSize);

        ArgumentCaptor<PutObjectArgs> captor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(client).putObject(captor.capture());
        assertThat(captor.getValue().objectSize()).isEqualTo(objectSize);
        assertThat(captor.getValue().partCount()).isGreaterThan(1);
    }
}
