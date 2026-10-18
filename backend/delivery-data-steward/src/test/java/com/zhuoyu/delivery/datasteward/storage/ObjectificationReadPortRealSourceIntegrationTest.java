package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceExecutionScope;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantTestSupport;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRequest;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ObjectificationReadPortRealSourceIntegrationTest {

    @Test
    void readsTwoRvtAndTwoIfcSourcesThroughPinnedMinioRanges() throws Exception {
        String fixtureText = environment("BIM_LW_SOURCE_FIXTURES");
        assumeTrue(fixtureText != null, "real source integration environment is not configured");

        List<Fixture> fixtures = Arrays.stream(fixtureText.split(","))
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .map(Fixture::parse)
            .toList();
        assertThat(fixtures).hasSize(4);
        assertThat(fixtures.stream().filter(fixture -> "RVT".equals(fixture.format())).count())
            .isEqualTo(2);
        assertThat(fixtures.stream().filter(fixture -> "IFC".equals(fixture.format())).count())
            .isEqualTo(2);

        DriverManagerDataSource dataSource = new ReadOnlyDriverManagerDataSource();
        dataSource.setUrl(requiredEnvironment("BIM_LW_SOURCE_DB_URL"));
        dataSource.setUsername(requiredEnvironment("BIM_LW_SOURCE_DB_USERNAME"));
        dataSource.setPassword(requiredEnvironment("BIM_LW_SOURCE_DB_PASSWORD"));

        StorageProperties properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint(requiredEnvironment("BIM_LW_SOURCE_MINIO_ENDPOINT"));
        minio.setAccessKey(requiredEnvironment("BIM_LW_SOURCE_MINIO_ACCESS_KEY"));
        minio.setSecretKey(requiredEnvironment("BIM_LW_SOURCE_MINIO_SECRET_KEY"));
        minio.setDefaultBucket(requiredEnvironment("BIM_LW_SOURCE_MINIO_BUCKET"));
        properties.setMinio(minio);

        ExactSourceGrantTestSupport.Pair capabilities =
            ExactSourceGrantTestSupport.create(java.time.Duration.ofMinutes(30));
        ObjectificationReadPort port = new StorageService(
            properties,
            new NamedParameterJdbcTemplate(dataSource),
            null,
            capabilities.validator()
        );
        for (Fixture fixture : fixtures) {
            ExactSourceGrant grant = capabilities.issuer().issue(
                new ExactSourceGrantRequest(
                    fixture.binding(),
                    new ExactSourceExecutionScope(
                        7001L,
                        6001L,
                        3L,
                        "b".repeat(64),
                        "bim-lw-v2-source-materialization"
                    )
                )
            );
            ObjectificationReadPort.ObjectifiedSource source = port.describe(grant);
            assertThat(source.sourceFormat()).isEqualTo(fixture.format());
            assertThat(source.checksum()).isEqualTo(fixture.checksum());
            assertThat(source.sizeBytes()).isPositive();

            long length = Math.min(1024L, source.sizeBytes());
            try (ObjectificationReadPort.ObjectRange range = port.openRange(
                grant,
                0L,
                length
            )) {
                byte[] prefix = range.inputStream().readNBytes((int) length);
                assertThat(prefix).hasSize((int) length);
                if ("IFC".equals(fixture.format())) {
                    assertThat(new String(prefix, StandardCharsets.US_ASCII))
                        .startsWith("ISO-10303-21");
                }
            }
        }
    }

    private String requiredEnvironment(String name) {
        String value = environment(name);
        if (value == null) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private String environment(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record Fixture(
        long projectId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long objectVersionId,
        long storageObjectId,
        String physicalObjectVersionId,
        String checksum,
        long sizeBytes,
        String mimeType,
        String format
    ) {

        private static Fixture parse(String encoded) {
            String[] parts = encoded.split(":", -1);
            if (parts.length != 11) {
                throw new IllegalArgumentException("invalid source fixture");
            }
            return new Fixture(
                Long.parseLong(parts[0]),
                Long.parseLong(parts[1]),
                Long.parseLong(parts[2]),
                Long.parseLong(parts[3]),
                Long.parseLong(parts[4]),
                Long.parseLong(parts[5]),
                parts[6],
                parts[7].toLowerCase(),
                Long.parseLong(parts[8]),
                parts[9].toLowerCase(),
                parts[10].toUpperCase()
            );
        }

        private ExactSourceBinding binding() {
            return new ExactSourceBinding(
                projectId,
                fileId,
                revisionId,
                sourceRevisionObjectId,
                objectVersionId,
                storageObjectId,
                physicalObjectVersionId,
                checksum,
                sizeBytes,
                mimeType,
                format
            );
        }
    }

    private static final class ReadOnlyDriverManagerDataSource extends DriverManagerDataSource {

        @Override
        protected Connection getConnectionFromDriverManager(
            String url,
            java.util.Properties props
        ) throws SQLException {
            Connection connection = super.getConnectionFromDriverManager(url, props);
            connection.setReadOnly(true);
            return connection;
        }
    }
}
