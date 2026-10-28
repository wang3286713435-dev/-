package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "NAS_CANDIDATE_MYSQL_URL", matches = ".+")
class NasLocatorScaleMysqlIntegrationTest {
    @Test
    void boundedMetadataLockFailureThenUpgradePreservesEveryOriginalBindingValue() throws Exception {
        try (var fixture = new NasCandidateQueryFixture()) {
            var evidence = new LinkedHashMap<String, Object>();
            evidence.put("snapshotSha256", fixture.snapshotSha);
            evidence.put("fixtureRows", fixture.counts);
            evidence.put("mysql", fixture.jdbc.queryForObject("SELECT VERSION()", String.class));
            var history = fixture.jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
            var columns = fixture.jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE()
                AND table_name='data_file_source_bindings' ORDER BY ordinal_position
                """, String.class);
            String before = digest(fixture, columns);
            long bindings = fixture.jdbc.queryForObject("SELECT COUNT(*) FROM data_file_source_bindings", Long.class);
            assertThat(bindings).isGreaterThan(100_000);
            try (var connection = fixture.dataSource.getConnection(); var executor = Executors.newSingleThreadExecutor()) {
                connection.setAutoCommit(false);
                try (var statement = connection.createStatement();
                     var ignored = statement.executeQuery("SELECT id FROM data_file_source_bindings LIMIT 1")) {
                    long started = System.nanoTime();
                    var migration = executor.submit(() -> fixture.migrate("107"));
                    assertThatThrownBy(() -> migration.get(30, TimeUnit.SECONDS))
                        .hasStackTraceContaining("Lock wait timeout exceeded");
                    long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                    assertThat(elapsed).isBetween(14_000L, 29_000L);
                    evidence.put("metadataLockFailureMs", elapsed);
                    assertThat(fixture.jdbc.queryForObject("""
                        SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                        AND table_name='data_file_source_bindings' AND column_name='current_locator_digest'
                        """, Integer.class)).isZero();
                    assertThat(fixture.jdbc.queryForObject("""
                        SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE()
                        AND table_name='data_file_source_bindings' AND index_name='uk_file_source_binding_locator_token'
                        """, Integer.class)).isEqualTo(4);
                } finally {
                    connection.rollback();
                }
            }
            assertThat(fixture.jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0 AND version='107'", Integer.class)).isEqualTo(1);
            Flyway.configure().dataSource(fixture.dataSource).locations("classpath:db/migration").load().repair();
            long started = System.nanoTime();
            assertThat(fixture.migrate("107")).isEqualTo(1);
            evidence.put("migrationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            assertThat(digest(fixture, columns)).isEqualTo(before);
            assertThat(fixture.jdbc.queryForObject("SELECT COUNT(*) FROM data_file_source_bindings", Long.class)).isEqualTo(bindings);
            assertThat(fixture.jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=106 ORDER BY installed_rank")).isEqualTo(history);
            assertThat(fixture.migrate("107")).isZero();
            assertThat(fixture.jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0", Integer.class)).isZero();
            evidence.put("allOriginalBindingColumnsSha256", before);
            evidence.put("bindingCount", bindings);
            evidence.put("repeatMigrations", 0);
            evidence.put("formalWrites", 0);
            String output = System.getenv("NAS_CANDIDATE_EVIDENCE_DIR");
            if (output != null) {
                Path directory = Path.of(output);
                if (!directory.isAbsolute() || !Files.isDirectory(directory)) throw new IllegalStateException("Private evidence directory required");
                new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(directory.resolve("locator-scale.json").toFile(), evidence);
            }
        }
    }

    private static String digest(NasCandidateQueryFixture fixture, List<String> columns) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        List<String> quoted = new ArrayList<>();
        for (String column : columns) {
            if (!column.matches("[a-z_]+")) throw new IllegalStateException("Unexpected column name");
            quoted.add("`" + column + "`");
        }
        try (var connection = fixture.dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT " + String.join(",", quoted) + " FROM data_file_source_bindings ORDER BY id")) {
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    for (int i = 1; i <= columns.size(); i++) {
                        String value = rows.getString(i);
                        byte[] bytes = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
                        digest.update(ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
                        if (bytes != null) digest.update(bytes);
                    }
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
