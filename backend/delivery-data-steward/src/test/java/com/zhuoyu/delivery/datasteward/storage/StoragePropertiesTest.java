package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoragePropertiesTest {

    private static final String ENV_FILE_PROPERTY =
        "delivery.local-minio-env-file";
    private static final String ENDPOINT_PROPERTY =
        "delivery.storage.minio.endpoint";
    private static final String BUCKET_PROPERTY =
        "delivery.storage.minio.default-bucket";

    @TempDir
    Path tempDirectory;

    @AfterEach
    void clearSystemProperties() {
        System.clearProperty(ENV_FILE_PROPERTY);
        System.clearProperty(ENDPOINT_PROPERTY);
        System.clearProperty(BUCKET_PROPERTY);
    }

    @Test
    void privateFileSuppliesLocalDefaultsWhenNoExplicitProviderSettingExists()
        throws Exception {
        Path envFile = privateEnvFile();
        System.setProperty(ENV_FILE_PROPERTY, envFile.toString());
        StorageProperties properties = new StorageProperties();

        properties.loadPrivateLocalMinioEnv();

        assertThat(properties.getMinio().isEnabled()).isTrue();
        assertThat(properties.getMinio().getEndpoint())
            .isEqualTo("http://private-minio.invalid:9000");
        assertThat(properties.getMinio().getDefaultBucket())
            .isEqualTo("private-bucket");
    }

    @Test
    void explicitRuntimeProviderSettingsWinOverPrivateFileDefaults()
        throws Exception {
        Path envFile = privateEnvFile();
        System.setProperty(ENV_FILE_PROPERTY, envFile.toString());
        System.setProperty(ENDPOINT_PROPERTY, "http://isolated-minio:9000");
        System.setProperty(BUCKET_PROPERTY, "isolated-bucket");
        StorageProperties properties = new StorageProperties();
        properties.getMinio().setEndpoint("http://isolated-minio:9000");
        properties.getMinio().setDefaultBucket("isolated-bucket");

        properties.loadPrivateLocalMinioEnv();

        assertThat(properties.getMinio().getEndpoint())
            .isEqualTo("http://isolated-minio:9000");
        assertThat(properties.getMinio().getDefaultBucket())
            .isEqualTo("isolated-bucket");
    }

    private Path privateEnvFile() throws Exception {
        Path envFile = tempDirectory.resolve("nas-minio.env");
        Files.writeString(envFile, """
            DELIVERY_MINIO_ENABLED=true
            DELIVERY_MINIO_ENDPOINT=http://private-minio.invalid:9000
            DELIVERY_MINIO_ACCESS_KEY=private-access
            DELIVERY_MINIO_SECRET_KEY=private-secret-value
            DELIVERY_MINIO_DEFAULT_BUCKET=private-bucket
            """);
        return envFile;
    }
}
