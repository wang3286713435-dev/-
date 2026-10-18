package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class TencentCosTinyAcceptanceFixtureIntegrationTest {

    private static final Set<PosixFilePermission> OWNER_READ_WRITE = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE
    );

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_COS_FIXTURE_ACTION", matches = "upload|cleanup")
    void managesOneExplicitlyScopedOneKilobyteAcceptanceObject() throws Exception {
        Path configPath = Path.of(required("FILE_DELIVERY_COS_TEST_CONFIG"));
        Path manifestPath = Path.of(required("FILE_DELIVERY_COS_FIXTURE_MANIFEST"));
        String action = required("FILE_DELIVERY_COS_FIXTURE_ACTION");
        FileDeliveryProperties properties = properties(configPath);

        try (TencentCosCacheGateway gateway = TencentCosCacheGateway.create(properties)) {
            gateway.validateConnection();
            if ("cleanup".equals(action)) {
                Properties manifest = loadManifest(manifestPath);
                gateway.delete(required(manifest, "objectRef"));
                assertThat(gateway.find(required(manifest, "objectRef"))).isEmpty();
                Files.deleteIfExists(manifestPath);
                return;
            }

            byte[] bytes = acceptanceBytes();
            String checksum = sha256(bytes);
            String objectRef = CloudCacheObjectKey.forCache(
                properties.getCos().getPrefix(),
                UUID.randomUUID(),
                checksum
            );
            try {
                CloudCacheGateway.MultipartUpload upload = gateway.initiateMultipart(
                    objectRef,
                    "application/octet-stream",
                    checksum,
                    bytes.length
                );
                CloudCacheGateway.UploadedPart part = gateway.uploadPart(
                    objectRef,
                    upload.uploadId(),
                    1,
                    new ByteArrayInputStream(bytes),
                    bytes.length
                );
                CloudCacheGateway.CloudObject completed = gateway.completeMultipart(
                    objectRef,
                    upload.uploadId(),
                    List.of(part)
                );
                assertThat(completed.sizeBytes()).isEqualTo(bytes.length);
                assertThat(completed.sourceChecksum()).isEqualTo(checksum);
                try (InputStream range = gateway.openRange(objectRef, 0L, bytes.length)) {
                    assertThat(range.readAllBytes()).containsExactly(bytes);
                }
                writeManifest(manifestPath, objectRef, checksum, bytes.length);
            } catch (Throwable failure) {
                gateway.delete(objectRef);
                throw failure;
            }
        }
    }

    private static byte[] acceptanceBytes() {
        byte[] source = "zhuoyu-v100-public-share-acceptance\n"
            .getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[1024];
        for (int offset = 0; offset < bytes.length; offset++) {
            bytes[offset] = source[offset % source.length];
        }
        return bytes;
    }

    private static void writeManifest(
        Path manifestPath,
        String objectRef,
        String checksum,
        long sizeBytes
    ) throws Exception {
        Properties manifest = new Properties();
        manifest.setProperty("objectRef", objectRef);
        manifest.setProperty("checksum", checksum);
        manifest.setProperty("sizeBytes", Long.toString(sizeBytes));
        manifest.setProperty("mimeType", "application/octet-stream");
        Files.deleteIfExists(manifestPath);
        Files.createFile(manifestPath);
        Files.setPosixFilePermissions(manifestPath, OWNER_READ_WRITE);
        try (var output = Files.newOutputStream(manifestPath)) {
            manifest.store(output, "isolated V100 COS fixture; contains no credentials");
        }
    }

    private static Properties loadManifest(Path path) throws Exception {
        assertThat(Files.getPosixFilePermissions(path)).containsExactlyInAnyOrderElementsOf(
            OWNER_READ_WRITE
        );
        Properties values = new Properties();
        try (var input = Files.newInputStream(path)) {
            values.load(input);
        }
        return values;
    }

    private static FileDeliveryProperties properties(Path configPath) throws Exception {
        assertThat(Files.isRegularFile(configPath)).isTrue();
        assertThat(Files.getPosixFilePermissions(configPath))
            .containsExactlyInAnyOrderElementsOf(OWNER_READ_WRITE);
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
