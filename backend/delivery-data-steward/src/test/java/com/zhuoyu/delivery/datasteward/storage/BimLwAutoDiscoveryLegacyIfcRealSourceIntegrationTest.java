package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceExecutionScope;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRequest;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantTestSupport;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(
    named = "BIM_LW_AUTO_DISCOVERY_SOURCE_FIXTURE",
    matches = ".+"
)
class BimLwAutoDiscoveryLegacyIfcRealSourceIntegrationTest {

    @Test
    void readsLegacyIfcHeaderThroughPinnedMinioRangeWithChineseObjectKey()
        throws Exception {
        Fixture fixture = Fixture.parse(required("BIM_LW_AUTO_DISCOVERY_SOURCE_FIXTURE"));
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            required("BIM_LW_AUTO_DISCOVERY_SOURCE_DB_URL"),
            required("BIM_LW_AUTO_DISCOVERY_SOURCE_DB_USER"),
            required("BIM_LW_AUTO_DISCOVERY_SOURCE_DB_PASSWORD")
        );
        NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(dataSource);
        String objectKey = jdbc.getJdbcTemplate().queryForObject(
            "SELECT object_key FROM data_storage_objects WHERE id = ?",
            String.class,
            fixture.storageObjectId()
        );
        assertThat(objectKey).contains("中文");

        StorageProperties properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint(required("BIM_LW_AUTO_DISCOVERY_SOURCE_MINIO_ENDPOINT"));
        minio.setAccessKey(required("BIM_LW_AUTO_DISCOVERY_SOURCE_MINIO_ACCESS_KEY"));
        minio.setSecretKey(required("BIM_LW_AUTO_DISCOVERY_SOURCE_MINIO_SECRET_KEY"));
        minio.setDefaultBucket(required("BIM_LW_AUTO_DISCOVERY_SOURCE_MINIO_BUCKET"));
        properties.setMinio(minio);

        ExactSourceGrantTestSupport.Pair grants =
            ExactSourceGrantTestSupport.create(Duration.ofMinutes(5));
        ObjectificationReadPort sources = new StorageService(
            properties,
            jdbc,
            null,
            grants.validator()
        );
        ExactSourceGrant grant = grants.issuer().issue(new ExactSourceGrantRequest(
            fixture.binding(),
            new ExactSourceExecutionScope(
                41L,
                fixture.fileId(),
                1L,
                "f".repeat(64),
                "bim-lw-v2-auto-discovery"
            )
        ));

        ObjectificationReadPort.ObjectifiedSource described = sources.describe(grant);
        assertThat(described.projectId()).isEqualTo(fixture.projectId());
        assertThat(described.fileId()).isEqualTo(fixture.fileId());
        assertThat(described.checksum()).isEqualTo(fixture.checksum());
        assertThat(described.sizeBytes()).isEqualTo(fixture.sizeBytes());
        assertThat(described.sourceFormat()).isEqualTo("IFC");

        long length = Math.min(4096L, described.sizeBytes());
        try (ObjectificationReadPort.ObjectRange range = sources.openRange(
            grant,
            0L,
            length
        )) {
            byte[] bytes = range.inputStream().readNBytes(Math.toIntExact(length));
            assertThat(bytes).hasSize(Math.toIntExact(length));
            assertThat(new String(bytes, StandardCharsets.US_ASCII))
                .startsWith("ISO-10303-21;");
            assertThat(range.checksum()).isEqualTo(fixture.checksum());
            assertThat(range.totalSizeBytes()).isEqualTo(fixture.sizeBytes());
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value.trim();
    }

    private record Fixture(
        long projectId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        long storageObjectId,
        String physicalObjectVersionId,
        String checksum,
        long sizeBytes
    ) {
        private static Fixture parse(String encoded) {
            String[] parts = encoded.split("\\|", -1);
            if (parts.length != 9) {
                throw new IllegalArgumentException("invalid legacy IFC source fixture");
            }
            return new Fixture(
                Long.parseLong(parts[0]),
                Long.parseLong(parts[1]),
                Long.parseLong(parts[2]),
                Long.parseLong(parts[3]),
                Long.parseLong(parts[4]),
                Long.parseLong(parts[5]),
                parts[6],
                parts[7].toLowerCase(java.util.Locale.ROOT),
                Long.parseLong(parts[8])
            );
        }

        private ExactSourceBinding binding() {
            return new ExactSourceBinding(
                projectId,
                fileId,
                revisionId,
                revisionObjectId,
                objectVersionId,
                storageObjectId,
                physicalObjectVersionId,
                checksum,
                sizeBytes,
                "application/octet-stream",
                "IFC"
            );
        }
    }
}
