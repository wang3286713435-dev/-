package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "BIM_LW_V96_FRESH_MYSQL_URL", matches = ".+")
class BimLwV2V96MysqlIntegrationTest {

    @Test
    void migratesFreshAndV95UpgradeDatabasesWithTheSameV96Contract() {
        migrateAndVerify(required("BIM_LW_V96_FRESH_MYSQL_URL"), false);
        migrateAndVerify(required("BIM_LW_V96_UPGRADE_MYSQL_URL"), true);
    }

    private static void migrateAndVerify(String url, boolean upgradeFromV95) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url,
            required("BIM_LW_V96_MYSQL_USER"),
            required("BIM_LW_V96_MYSQL_PASSWORD")
        );
        if (upgradeFromV95) {
            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target("95").cleanDisabled(true).load().migrate();
            assertThat(version(dataSource)).isEqualTo("95");
        }
        Flyway flyway = Flyway.configure().dataSource(dataSource)
            .locations("classpath:db/migration").cleanDisabled(true).load();
        flyway.migrate();
        flyway.validate();

        assertThat(version(dataSource)).isEqualTo("96");
        JdbcTemplate sql = new JdbcTemplate(dataSource);
        assertThat(existingTables(sql)).containsExactlyInAnyOrder(
            "visualization_bim_lw_viewer_launches",
            "visualization_bim_lw_viewer_sessions",
            "visualization_bim_worker_binding_maintenance_events"
        );
        assertThat(sql.queryForObject("""
            SELECT COUNT(*) FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_worker_attempt_bindings'
              AND index_name = 'uk_bim_worker_binding_maintenance_scope'
            """, Integer.class)).isEqualTo(4);
        assertThat(sql.queryForObject("""
            SELECT COUNT(*) FROM information_schema.table_constraints
            WHERE constraint_schema = DATABASE()
              AND table_name IN (
                'visualization_bim_lw_viewer_launches',
                'visualization_bim_lw_viewer_sessions',
                'visualization_bim_worker_binding_maintenance_events'
              ) AND constraint_type = 'FOREIGN KEY'
            """, Integer.class)).isGreaterThanOrEqualTo(6);
        assertThat(indexColumnCount(
            sql,
            "visualization_bim_lw_artifact_sets",
            "uk_bim_lw_artifact_viewer_scope"
        )).isEqualTo(8);
        assertThat(foreignKeyColumnCount(
            sql,
            "visualization_bim_lw_viewer_launches",
            "fk_bim_lw_viewer_launch_artifact"
        )).isEqualTo(8);
        assertThat(foreignKeyColumnCount(
            sql,
            "visualization_bim_lw_viewer_sessions",
            "fk_bim_lw_viewer_session_launch"
        )).isEqualTo(13);
        assertThat(foreignKeyColumnCount(
            sql,
            "visualization_bim_lw_viewer_sessions",
            "fk_bim_lw_viewer_session_artifact"
        )).isEqualTo(8);
    }

    private static int indexColumnCount(
        JdbcTemplate sql,
        String table,
        String index
    ) {
        return sql.queryForObject("""
            SELECT COUNT(*) FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = ?
              AND index_name = ?
            """, Integer.class, table, index);
    }

    private static int foreignKeyColumnCount(
        JdbcTemplate sql,
        String table,
        String constraint
    ) {
        return sql.queryForObject("""
            SELECT COUNT(*) FROM information_schema.key_column_usage
            WHERE constraint_schema = DATABASE()
              AND table_name = ?
              AND constraint_name = ?
              AND referenced_table_name IS NOT NULL
            """, Integer.class, table, constraint);
    }

    private static List<String> existingTables(JdbcTemplate sql) {
        return sql.queryForList("""
            SELECT table_name FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name IN (
                'visualization_bim_lw_viewer_launches',
                'visualization_bim_lw_viewer_sessions',
                'visualization_bim_worker_binding_maintenance_events'
              )
            """, String.class);
    }

    private static String version(DriverManagerDataSource dataSource) {
        return new JdbcTemplate(dataSource).queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
