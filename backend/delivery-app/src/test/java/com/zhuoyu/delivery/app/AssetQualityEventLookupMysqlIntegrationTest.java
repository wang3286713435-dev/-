package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.asset.repository.AssetQualityRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "PROJECT_READY_MYSQL_URL", matches = ".+")
class AssetQualityEventLookupMysqlIntegrationTest {
    private static final long ACTOR = 9_300_000_001L;
    private static final long PROJECT = 9_300_000_002L;
    private static JdbcTemplate admin;
    private static String schema;
    private static boolean created;
    private static JdbcTemplate jdbc;
    private static AssetQualityRepository repository;
    private static QueryProbe probe;

    @BeforeAll
    static void setup() {
        String url = System.getenv("PROJECT_READY_MYSQL_URL");
        String container = System.getenv("PROJECT_READY_MYSQL_CONTAINER_ID");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{5}/mysql(?:\\?.*)?")
            || container == null || !container.matches("[a-f0-9]{64}")) {
            throw new IllegalStateException("An owned loopback MySQL container is required");
        }
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        assertThat(admin.queryForObject("SELECT @@hostname", String.class)).isEqualTo(container.substring(0, 12));
        assertThat(admin.queryForObject("SELECT VERSION()", String.class)).matches("8\\.(0\\.39|4\\.[0-9]+).*");
        schema = "project_ready_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        created = true;
        var source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("108").load().migrate();
        jdbc = new JdbcTemplate(source);
        probe = new QueryProbe(jdbc);
        repository = new AssetQualityRepository(probe);
        jdbc.update("INSERT INTO core_users(id,username,password_hash,display_name,status) VALUES (?,'isolated-event-actor','not-a-login-credential','Isolated event actor','ACTIVE'),(?,'isolated-event-revoked','not-a-login-credential','Revoked actor','ACTIVE')", ACTOR, ACTOR + 10);
        jdbc.update("INSERT INTO core_projects(id,code,name,industry_type,asset_source,deleted) VALUES (?,'EVENT-A','Event A','TEST','NAS_REAL',0),(?,'EVENT-B','Event B','TEST','FEISHU',0),(?,'EVENT-C','Event C','TEST','NAS_REAL',1),(?,'EVENT-D','Event D','TEST','FEISHU',0)", PROJECT, PROJECT + 1, PROJECT + 2, PROJECT + 3);
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) SELECT ?,?,id FROM core_roles WHERE deleted=0 AND code IN ('PROJECT_ADMIN','PROJECT_VIEWER')", ACTOR, PROJECT);
        for (long project : List.of(PROJECT + 2, PROJECT + 3)) {
            jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) SELECT ?,?,id FROM core_roles WHERE deleted=0 AND code='PROJECT_VIEWER'", ACTOR, project);
        }
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id,deleted) SELECT ?,?,id,1 FROM core_roles WHERE deleted=0 AND code='PROJECT_VIEWER'", ACTOR + 10, PROJECT);
        jdbc.update("""
            INSERT INTO data_asset_events(id,event_type,project_id,action_code,operator_id,created_at)
            VALUES (9301,'FILE',?,'create',?,'2026-01-02 00:00:00'),
                   (9302,'FILE',?,'update',?,'2026-01-01 00:00:00'),
                   (9303,'FILE',?,'create',?,'2026-01-03 00:00:00'),
                   (9304,'SCAN',NULL,'create',?,'2026-01-04 00:00:00'),
                   (9305,'SCAN',NULL,'create',?,'2026-01-05 00:00:00'),
                   (9306,'FILE',?,'create',?,'2026-01-06 00:00:00'),
                   (9307,'FILE',?,'create',?,'2026-01-07 00:00:00')
            """, PROJECT, ACTOR, PROJECT, ACTOR, PROJECT + 1, ACTOR, ACTOR, ACTOR + 10,
            PROJECT + 2, ACTOR, PROJECT + 3, ACTOR);
        var rowsBefore = jdbc.queryForList("SELECT * FROM data_asset_events ORDER BY id");
        var historyBefore = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        var columnsBefore = jdbc.queryForList("SELECT COLUMN_NAME,COLUMN_TYPE,IS_NULLABLE,COLUMN_DEFAULT,EXTRA FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_asset_events' ORDER BY ORDINAL_POSITION");
        var indexesBefore = jdbc.queryForList("SELECT INDEX_NAME,SEQ_IN_INDEX,COLUMN_NAME,NON_UNIQUE FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_asset_events' ORDER BY INDEX_NAME,SEQ_IN_INDEX");
        var migrated = Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        assertThat(migrated.migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT * FROM data_asset_events ORDER BY id")).isEqualTo(rowsBefore);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=108 ORDER BY installed_rank")).isEqualTo(historyBefore);
        assertThat(jdbc.queryForList("SELECT COLUMN_NAME,COLUMN_TYPE,IS_NULLABLE,COLUMN_DEFAULT,EXTRA FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_asset_events' ORDER BY ORDINAL_POSITION")).isEqualTo(columnsBefore);
        assertThat(jdbc.queryForList("SELECT INDEX_NAME,SEQ_IN_INDEX,COLUMN_NAME,NON_UNIQUE FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_asset_events' AND INDEX_NAME<>'idx_asset_event_project_created_operator' ORDER BY INDEX_NAME,SEQ_IN_INDEX")).isEqualTo(indexesBefore);
        assertThat(Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate().migrationsExecuted).isZero();
    }

    @Test
    void latestEventHasProjectTimeCoveringIndex() {
        assertThat(jdbc.queryForList("""
            SELECT COLUMN_NAME FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_asset_events'
              AND INDEX_NAME='idx_asset_event_project_created_operator' AND NON_UNIQUE=1
            ORDER BY SEQ_IN_INDEX
            """, String.class)).containsExactly("project_id", "created_at", "operator_id");
    }

    @Test
    void latestEventUsesBoundedIndexSeeksRatherThanReadingEveryHistoricalEvent() {
        assertThat(repository.latestEventAt(ACTOR, PROJECT, null)).isEqualTo(Instant.parse("2026-01-02T00:00:00Z"));
        assertThat(probe.sql.replaceAll("\\s+", " "))
            .contains("FORCE INDEX (idx_asset_event_project_created_operator)")
            .contains("ORDER BY e.project_id DESC, e.created_at DESC LIMIT 1");
        assertThat(probe.plan()).contains("idx_asset_event_project_created_operator");
    }

    @Test
    void newestTimestampPreservesAllExistingMembershipAndSourceFilterSemantics() {
        for (long actor : List.of(ACTOR, ACTOR + 10, ACTOR + 20)) {
            for (Long project : new Long[] {null, PROJECT, PROJECT + 1, PROJECT + 2, PROJECT + 3}) {
                for (String source : new String[] {null, "", "NAS_REAL", "NAS*", "FEISHU", "MISSING"}) {
                    assertThat(repository.latestEventAt(actor, project, source))
                        .as("actor=%s project=%s source=%s", actor, project, source)
                        .isEqualTo(referenceLatest(actor, project, source));
                }
            }
        }
        assertThat(repository.latestEventAt(ACTOR, PROJECT, null)).isEqualTo(Instant.parse("2026-01-02T00:00:00Z"));
        assertThat(repository.latestEventAt(ACTOR, PROJECT + 1, null)).isNull();
        assertThat(repository.latestEventAt(ACTOR + 10, PROJECT, null)).isNull();
        assertThat(repository.latestEventAt(ACTOR + 10, null, null)).isEqualTo(Instant.parse("2026-01-05T00:00:00Z"));
    }

    @Test
    void freshChainHasExactlyOneSuccessfulV109() {
        String fresh = schema + "_fresh";
        admin.execute("CREATE DATABASE `" + fresh + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            String url = System.getenv("PROJECT_READY_MYSQL_URL");
            var source = new DriverManagerDataSource(url.replace("/mysql", "/" + fresh), "root", "");
            assertThat(Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate().migrationsExecuted).isEqualTo(106);
            var freshJdbc = new JdbcTemplate(source);
            assertThat(freshJdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0", Integer.class)).isZero();
            assertThat(freshJdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='109' AND success=1", Integer.class)).isEqualTo(1);
        } finally {
            admin.execute("DROP DATABASE `" + fresh + "`");
        }
    }

    private static Instant referenceLatest(long actor, Long project, String source) {
        String sql = """
            SELECT MAX(e.created_at)
            FROM data_asset_events e
            LEFT JOIN core_projects p ON p.id=e.project_id AND p.deleted=0
            WHERE ((e.project_id IS NOT NULL AND EXISTS (
                SELECT 1 FROM core_user_project_roles upr WHERE upr.project_id=e.project_id
                  AND upr.user_id=:userId AND upr.deleted=0
            )) OR (e.project_id IS NULL AND e.operator_id=:userId))
            """;
        var parameters = new MapSqlParameterSource("userId", actor);
        if (project != null) {
            sql += " AND e.project_id=:projectId";
            parameters.addValue("projectId", project);
        }
        if (source != null && !source.isBlank()) {
            sql += " AND p.id IS NOT NULL";
            if (source.endsWith("*")) {
                sql += " AND p.asset_source LIKE :source";
                parameters.addValue("source", source.substring(0, source.length() - 1) + "%");
            } else {
                sql += " AND p.asset_source=:source";
                parameters.addValue("source", source);
            }
        }
        Timestamp value = new NamedParameterJdbcTemplate(jdbc).queryForObject(sql, parameters, Timestamp.class);
        return value == null ? null : value.toInstant();
    }

    @AfterAll
    static void cleanup() {
        if (created) admin.execute("DROP DATABASE `" + schema + "`");
    }

    private static final class QueryProbe extends NamedParameterJdbcTemplate {
        private String sql;
        private SqlParameterSource parameters;

        QueryProbe(JdbcTemplate jdbc) { super(jdbc); }

        @Override
        public <T> T queryForObject(String sql, SqlParameterSource parameters, Class<T> type) {
            this.sql = sql;
            this.parameters = parameters;
            return super.queryForObject(sql, parameters, type);
        }

        String plan() { return super.queryForObject("EXPLAIN FORMAT=JSON " + sql, parameters, String.class); }
    }
}
