package com.zhuoyu.delivery.visualization.bimlw.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zhuoyu.delivery.datasteward.storage.StorageProperties;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceExecutionScope;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRequest;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BimSourceMaterializerRealSourceIntegrationTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void materializesTwoRvtAndTwoIfcSourcesFromPinnedMinioObjects()
        throws Exception {
        String fixtureText = environment("BIM_LW_SOURCE_FIXTURES");
        assumeTrue(
            fixtureText != null,
            "real source integration environment is not configured"
        );
        List<Fixture> fixtures = Arrays.stream(fixtureText.split(","))
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .map(Fixture::parse)
            .toList();
        assertThat(fixtures).hasSize(4);

        ExactSourceGrantTestSupport.Pair capabilities =
            ExactSourceGrantTestSupport.create(java.time.Duration.ofMinutes(30));
        ObjectificationReadPort sourcePort = realSourcePort(
            capabilities.validator()
        );
        BimSourceMaterializer materializer = new BimSourceMaterializer(sourcePort);
        for (int index = 0; index < fixtures.size(); index++) {
            Fixture fixture = fixtures.get(index);
            ExactSourceGrant grant = capabilities.issue(
                new ExactSourceGrantRequest(
                    fixture.binding(),
                    new ExactSourceExecutionScope(
                        7001L + index,
                        6001L,
                        3L,
                        "b".repeat(64),
                        "bim-lw-v2-source-materialization"
                    )
                )
            );
            Path attempt = temporaryDirectory.resolve("attempt-" + index);
            try (BimSourceMaterializer.MaterializedSource source =
                     materializer.materialize(
                         grant,
                         attempt
                     )) {
                assertThat(source.path())
                    .isRegularFile()
                    .hasSize(fixture.sizeBytes());
                assertThat(source.source().checksum())
                    .isEqualTo(fixture.checksum());
            }
            assertThat(attempt).doesNotExist();
        }
    }

    private ObjectificationReadPort realSourcePort(
        com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator validator
    ) {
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
        try {
            var constructor = StorageService.class.getDeclaredConstructor(
                StorageProperties.class,
                NamedParameterJdbcTemplate.class,
                org.springframework.transaction.support.TransactionTemplate.class,
                com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator.class
            );
            constructor.setAccessible(true);
            return constructor.newInstance(
                properties,
                new NamedParameterJdbcTemplate(dataSource),
                null,
                validator
            );
        } catch (ReflectiveOperationException unavailable) {
            throw new IllegalStateException(unavailable);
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

    private static final class ReadOnlyDriverManagerDataSource
        extends DriverManagerDataSource {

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
