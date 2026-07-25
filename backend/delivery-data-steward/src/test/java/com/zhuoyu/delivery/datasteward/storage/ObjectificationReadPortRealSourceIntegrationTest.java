package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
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

        ObjectificationReadPort port =
            new StorageService(properties, new NamedParameterJdbcTemplate(dataSource));
        for (Fixture fixture : fixtures) {
            ObjectificationReadPort.ObjectifiedSource source = port.describe(
                fixture.projectId(),
                fixture.fileId(),
                fixture.objectVersionId(),
                fixture.checksum()
            );
            assertThat(source.sourceFormat()).isEqualTo(fixture.format());
            assertThat(source.checksum()).isEqualTo(fixture.checksum());
            assertThat(source.sizeBytes()).isPositive();

            long length = Math.min(1024L, source.sizeBytes());
            try (ObjectificationReadPort.ObjectRange range = port.openRange(
                fixture.projectId(),
                fixture.fileId(),
                fixture.objectVersionId(),
                fixture.checksum(),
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
        long objectVersionId,
        String checksum,
        String format
    ) {

        private static Fixture parse(String encoded) {
            String[] parts = encoded.split(":", -1);
            if (parts.length != 5) {
                throw new IllegalArgumentException("invalid source fixture");
            }
            return new Fixture(
                Long.parseLong(parts[0]),
                Long.parseLong(parts[1]),
                Long.parseLong(parts[2]),
                parts[3].toLowerCase(),
                parts[4].toUpperCase()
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
