package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class TencentCosCacheGatewayIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_COS_TEST_CONFIG", matches = ".+")
    void testBucketSupportsMultipartHeadRangeDeleteAndFailClosedLookup() throws Exception {
        FileDeliveryProperties properties = properties(
            Path.of(required("FILE_DELIVERY_COS_TEST_CONFIG"))
        );
        byte[] first = new byte[5 * 1024 * 1024];
        byte[] second = new byte[257];
        Arrays.fill(first, (byte) 21);
        Arrays.fill(second, (byte) 42);
        byte[] completeBytes = new byte[first.length + second.length];
        System.arraycopy(first, 0, completeBytes, 0, first.length);
        System.arraycopy(second, 0, completeBytes, first.length, second.length);
        String checksum = sha256(completeBytes);
        String objectRef = objectRef(properties, UUID.randomUUID(), checksum);
        String abortedObjectRef = objectRef(properties, UUID.randomUUID(), sha256(second));

        try (TencentCosCacheGateway gateway = TencentCosCacheGateway.create(properties)) {
            gateway.validateConnection();
            try {
                var upload = gateway.initiateMultipart(
                    objectRef,
                    "application/octet-stream",
                    checksum,
                    completeBytes.length
                );
                var part1 = gateway.uploadPart(
                    objectRef, upload.uploadId(), 1,
                    new ByteArrayInputStream(first), first.length
                );
                var part2 = gateway.uploadPart(
                    objectRef, upload.uploadId(), 2,
                    new ByteArrayInputStream(second), second.length
                );
                assertThat(gateway.listParts(objectRef, upload.uploadId()))
                    .extracting(CloudCacheGateway.UploadedPart::partNumber)
                    .containsExactly(1, 2);
                var completed = gateway.completeMultipart(
                    objectRef,
                    upload.uploadId(),
                    List.of(part1, part2)
                );
                assertThat(completed.sizeBytes()).isEqualTo(completeBytes.length);
                assertThat(completed.sourceChecksum()).isEqualTo(checksum);
                assertThat(gateway.head(objectRef)).isEqualTo(completed);
                try (var range = gateway.openRange(objectRef, first.length - 4L, 8L)) {
                    assertThat(range.readAllBytes()).containsExactly(
                        first[first.length - 4], first[first.length - 3],
                        first[first.length - 2], first[first.length - 1],
                        second[0], second[1], second[2], second[3]
                    );
                }
                assertThat(gateway.signGet(objectRef, Duration.ofMinutes(5)).getScheme())
                    .isEqualTo("https");

                var aborted = gateway.initiateMultipart(
                    abortedObjectRef,
                    "application/octet-stream",
                    sha256(second),
                    second.length
                );
                gateway.abortMultipart(abortedObjectRef, aborted.uploadId());
            } finally {
                gateway.delete(objectRef);
                gateway.delete(abortedObjectRef);
            }
            assertThat(gateway.find(objectRef)).isEmpty();
            assertThat(gateway.find(abortedObjectRef)).isEmpty();
        }
    }

    private static String objectRef(
        FileDeliveryProperties properties,
        UUID cacheUuid,
        String checksum
    ) {
        return CloudCacheObjectKey.forCache(
            properties.getCos().getPrefix(),
            cacheUuid,
            checksum
        );
    }

    private static FileDeliveryProperties properties(Path configPath) throws Exception {
        assertThat(Files.isRegularFile(configPath)).isTrue();
        assertThat(Files.getPosixFilePermissions(configPath))
            .containsExactlyInAnyOrder(
                java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
            );
        Properties values = new Properties();
        try (var input = Files.newInputStream(configPath)) {
            values.load(input);
        }
        FileDeliveryProperties properties = new FileDeliveryProperties();
        properties.setEnabled(true);
        properties.setWorkerEnabled(false);
        properties.getCos().setEnabled(true);
        properties.getCos().setRegion(required(values, "delivery.file-delivery.cos.region"));
        properties.getCos().setBucket(required(values, "delivery.file-delivery.cos.bucket"));
        properties.getCos().setPrefix(required(values, "delivery.file-delivery.cos.prefix"));
        properties.getCos().setSecretId(required(values, "delivery.file-delivery.cos.secret-id"));
        properties.getCos().setSecretKey(required(values, "delivery.file-delivery.cos.secret-key"));
        return properties;
    }

    private static String required(Properties properties, String name) {
        String value = properties.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value.trim();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
