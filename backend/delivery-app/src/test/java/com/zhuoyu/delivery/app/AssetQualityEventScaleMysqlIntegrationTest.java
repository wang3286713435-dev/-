package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetQualityRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "PROJECT_QUALITY_SCALE_ROWS", matches = "[0-9]+")
class AssetQualityEventScaleMysqlIntegrationTest {
    @Test
    void projectHistoryIsReadThroughBoundedSeeksWithoutChangingAnyOriginalRow() throws Exception {
        int rows = Integer.parseInt(System.getenv("PROJECT_QUALITY_SCALE_ROWS"));
        assertThat(rows).isBetween(1_000_000, 8_000_000);
        String url = System.getenv("PROJECT_READY_MYSQL_URL");
        String container = System.getenv("PROJECT_READY_MYSQL_CONTAINER_ID");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{5}/mysql(?:\\?.*)?")
            || container == null || !container.matches("[a-f0-9]{64}")) {
            throw new IllegalStateException("An owned loopback MySQL container is required");
        }
        var admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT @@hostname", String.class)).isEqualTo(container.substring(0, 12));
        String schema = "project_ready_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            var source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,asset_source VARCHAR(32),deleted TINYINT NOT NULL DEFAULT 0) ENGINE=InnoDB");
            jdbc.execute("CREATE TABLE core_user_project_roles(id BIGINT PRIMARY KEY AUTO_INCREMENT,user_id BIGINT,project_id BIGINT,role_id BIGINT,deleted TINYINT NOT NULL DEFAULT 0,INDEX idx_fixture_membership(user_id,project_id,deleted)) ENGINE=InnoDB");
            jdbc.execute("CREATE TABLE data_asset_events(id BIGINT PRIMARY KEY,project_id BIGINT,operator_id BIGINT,created_at TIMESTAMP NOT NULL,INDEX idx_asset_event_project(project_id),INDEX idx_asset_event_created(created_at DESC)) ENGINE=InnoDB");
            jdbc.execute("INSERT INTO core_projects VALUES (1,'NAS_REAL',0),(2,'NAS_REAL',0)");
            jdbc.execute("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (7,1,1),(7,1,2)");
            jdbc.execute("CREATE TABLE fixture_digits(n INT PRIMARY KEY)");
            jdbc.execute("INSERT INTO fixture_digits VALUES (0),(1),(2),(3),(4),(5),(6),(7),(8),(9)");
            String numbers = "SELECT a.n+10*b.n+100*c.n+1000*d.n+10000*e.n AS n FROM fixture_digits a CROSS JOIN fixture_digits b CROSS JOIN fixture_digits c CROSS JOIN fixture_digits d CROSS JOIN fixture_digits e";
            var named = new NamedParameterJdbcTemplate(jdbc);
            for (int base = 0; base < rows; base += 100_000) {
                named.update("""
                    INSERT INTO data_asset_events(id,project_id,operator_id,created_at)
                    SELECT n+:base+1,CASE WHEN MOD(n+:base+1,20)<19 THEN 1 ELSE 2 END,
                        7,TIMESTAMP('2026-01-01')+INTERVAL MOD(n+:base,86400) SECOND
                    FROM (
                    """ + numbers + ") numbers WHERE n<:batch ORDER BY n",
                    new MapSqlParameterSource("base", base).addValue("batch", Math.min(100_000, rows - base)));
            }
            jdbc.execute("UPDATE data_asset_events SET created_at='2026-02-01 00:00:00' WHERE id=1");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_asset_events", Long.class)).isEqualTo(rows);
            long matchingRows = jdbc.queryForObject("SELECT COUNT(*) FROM data_asset_events WHERE project_id=1", Long.class);
            String rowsBefore = digest(source);
            Flyway.configure().dataSource(source).locations("classpath:db/migration").baselineVersion("108").load().baseline();
            var history = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
            var boundedJdbc = new JdbcTemplate(source);
            boundedJdbc.setQueryTimeout(3);
            var bounded = new NamedParameterJdbcTemplate(boundedJdbc);
            String oldSql = """
                SELECT MAX(e.created_at) FROM data_asset_events e
                LEFT JOIN core_projects p ON p.id=e.project_id AND p.deleted=0
                WHERE ((e.project_id IS NOT NULL AND EXISTS (
                    SELECT 1 FROM core_user_project_roles upr WHERE upr.project_id=e.project_id
                      AND upr.user_id=:userId AND upr.deleted=0
                )) OR (e.project_id IS NULL AND e.operator_id=:userId))
                AND e.project_id=:projectId
                """;
            long started = System.nanoTime();
            boolean baselineTimedOut = false;
            try {
                assertThat(bounded.queryForObject(oldSql, new MapSqlParameterSource("userId", 7L).addValue("projectId", 1L), Timestamp.class).toInstant())
                    .isEqualTo(Instant.parse("2026-02-01T00:00:00Z"));
            } catch (DataAccessException failure) {
                Throwable cause = failure;
                while (cause.getCause() != null) cause = cause.getCause();
                if (!cause.getClass().getSimpleName().contains("Timeout")) throw failure;
                baselineTimedOut = true;
            }
            long baselineMs = elapsed(started);
            started = System.nanoTime();
            assertThat(Flyway.configure().dataSource(source).locations("classpath:db/migration").target("109").load().migrate().migrationsExecuted).isEqualTo(1);
            long migrationMs = elapsed(started);
            assertThat(digest(source)).isEqualTo(rowsBefore);
            assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=108 ORDER BY installed_rank")).isEqualTo(history);
            var probe = new QueryProbe(boundedJdbc);
            var repository = new AssetQualityRepository(probe);
            started = System.nanoTime();
            assertThat(repository.latestEventAt(7L, 1L, null)).isEqualTo(Instant.parse("2026-02-01T00:00:00Z"));
            long scopedMs = elapsed(started);
            String scopedPlan = probe.plan();
            started = System.nanoTime();
            assertThat(repository.latestEventAt(7L, null, null)).isEqualTo(Instant.parse("2026-02-01T00:00:00Z"));
            long globalMs = elapsed(started);
            String globalPlan = probe.plan();
            started = System.nanoTime();
            assertThat(repository.latestEventAt(7L, null, "NAS_REAL")).isEqualTo(Instant.parse("2026-02-01T00:00:00Z"));
            long filteredMs = elapsed(started);
            var result = new LinkedHashMap<String, Object>();
            result.put("fixtureType", "SYNTHETIC_QUERY_EQUIVALENT_COMPACT_NOT_FORMAL_CLONE");
            result.put("engine", jdbc.queryForObject("SELECT VERSION()", String.class));
            result.put("rows", rows); result.put("matchingRows", matchingRows);
            result.put("baselineMs", baselineMs); result.put("baselineTimedOut", baselineTimedOut);
            result.put("migrationMs", migrationMs); result.put("scopedMs", scopedMs);
            result.put("globalMs", globalMs); result.put("filteredMs", filteredMs);
            result.put("rowsSha256", rowsBefore); result.put("originalRowsUnchanged", true);
            result.put("oldHistoryUnchanged", true);
            var mapper = new ObjectMapper();
            result.put("scopedPlan", mapper.readTree(scopedPlan)); result.put("globalPlan", mapper.readTree(globalPlan));
            Files.createDirectories(Path.of("target/surefire-reports"));
            Files.writeString(Path.of("target/surefire-reports/quality-event-scale-result.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result));
            assertThat(scopedMs).isLessThan(1000);
            assertThat(globalMs).isLessThan(1000);
            assertThat(filteredMs).isLessThan(1000);
            assertThat(scopedPlan).contains("idx_asset_event_project_created_operator");
            assertThat(globalPlan).contains("idx_asset_event_project_created_operator");
            assertThat(mapper.readTree(globalPlan).findValues("using_filesort"))
                .isNotEmpty().allMatch(value -> !value.asBoolean());
        } finally {
            admin.execute("DROP DATABASE `" + schema + "`");
        }
    }

    private static long elapsed(long started) { return (System.nanoTime() - started) / 1_000_000; }

    private static String digest(DriverManagerDataSource source) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var connection = source.getConnection();
             var statement = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows = statement.executeQuery("SELECT SHA2(CAST(JSON_ARRAY(id,project_id,operator_id,created_at) AS CHAR),256) FROM data_asset_events ORDER BY id")) {
                while (rows.next()) digest.update(rows.getString(1).getBytes(StandardCharsets.US_ASCII));
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static final class QueryProbe extends NamedParameterJdbcTemplate {
        private String sql;
        private SqlParameterSource parameters;

        QueryProbe(JdbcTemplate jdbc) { super(jdbc); }

        @Override
        public <T> T queryForObject(String sql, SqlParameterSource parameters, Class<T> type) {
            this.sql = sql; this.parameters = parameters;
            return super.queryForObject(sql, parameters, type);
        }

        String plan() { return super.queryForObject("EXPLAIN FORMAT=JSON " + sql, parameters, String.class); }
    }
}
