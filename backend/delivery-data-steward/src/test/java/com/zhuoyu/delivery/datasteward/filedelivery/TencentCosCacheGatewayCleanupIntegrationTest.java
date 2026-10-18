package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class TencentCosCacheGatewayCleanupIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_COS_TEST_CONFIG", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_COS_CLEANUP_REFS", matches = ".+")
    void removesOnlyTheRunScopedObjectsAndMultipartUploads() throws Exception {
        Path refsPath = Path.of(required("FILE_DELIVERY_COS_CLEANUP_REFS"));
        assertThat(Files.getPosixFilePermissions(refsPath))
            .containsExactlyInAnyOrder(
                java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
            );
        List<CleanupTarget> targets = Files.readAllLines(refsPath).stream()
            .filter(line -> !line.isBlank())
            .map(TencentCosCacheGatewayCleanupIntegrationTest::target)
            .toList();

        FileDeliveryProperties properties = properties(
            Path.of(required("FILE_DELIVERY_COS_TEST_CONFIG"))
        );
        try (TencentCosCacheGateway gateway = TencentCosCacheGateway.create(properties)) {
            for (CleanupTarget target : targets) {
                if (target.uploadId() != null) {
                    try {
                        gateway.abortMultipart(target.objectRef(), target.uploadId());
                    } catch (RuntimeException ignored) {
                        // A completed multipart upload cannot be aborted; its exact
                        // run-scoped object is still removed below.
                    }
                }
                gateway.delete(target.objectRef());
                assertThat(gateway.find(target.objectRef())).isEmpty();
            }
        }
    }

    private static CleanupTarget target(String line) {
        String[] columns = line.split("\\t", -1);
        if (columns.length == 0 || columns[0].isBlank()) {
            throw new IllegalArgumentException("cleanup object reference is required");
        }
        return new CleanupTarget(
            columns[0].trim(),
            columns.length > 1 && !columns[1].isBlank() ? columns[1].trim() : null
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

    private record CleanupTarget(String objectRef, String uploadId) {
    }
}
