package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(
    named = "BIM_LW_SHARED_VIEWER_V105_FRESH_URL",
    matches = ".+"
)
class BimLwSharedViewerV105MysqlIntegrationTest {

    @Test
    void freshAndV102UpgradeApplyV103V104V105InOrder() {
        verify(required("BIM_LW_SHARED_VIEWER_V105_FRESH_URL"), false);
        verify(required("BIM_LW_SHARED_VIEWER_V105_UPGRADE_URL"), true);
    }

    private static void verify(String url, boolean fromV102) {
        var dataSource = new DriverManagerDataSource(
            url,
            required("BIM_LW_SHARED_VIEWER_V105_MYSQL_USER"),
            required("BIM_LW_SHARED_VIEWER_V105_MYSQL_PASSWORD")
        );
        if (fromV102) {
            migrate(dataSource, "102");
            assertThat(version(dataSource)).isEqualTo("102");
        }
        migrate(dataSource, null);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(version(dataSource)).isEqualTo("105");
        assertThat(jdbc.queryForList("""
            SELECT version
            FROM flyway_schema_history
            WHERE success = 1 AND version IN ('103', '104', '105')
            ORDER BY installed_rank
            """, String.class)).isEqualTo(List.of("103", "104", "105"));
        assertThat(jdbc.queryForObject("SELECT VERSION()", String.class))
            .startsWith("8.4.");
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name IN (
                'visualization_bim_lw_preview_shares',
                'visualization_bim_lw_public_viewer_sessions'
              )
            """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_lw_component_projection_rows'
              AND column_name IN (
                'component_ref', 'parent_component_local_id',
                'component_external_id', 'bounds_min_x', 'bounds_max_z'
              )
            """, Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_lw_preview_shares'
              AND index_name = 'uk_bim_lw_preview_share_active_target'
              AND non_unique = 0
            """, Integer.class)).isOne();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_preview_shares
            """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_public_viewer_sessions
            """, Integer.class)).isZero();
    }

    private static void migrate(
        DriverManagerDataSource dataSource,
        String target
    ) {
        var configuration = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        Flyway flyway = configuration.load();
        flyway.migrate();
        flyway.validate();
    }

    private static String version(DriverManagerDataSource dataSource) {
        return new JdbcTemplate(dataSource).queryForObject("""
            SELECT version
            FROM flyway_schema_history
            WHERE success = 1
            ORDER BY installed_rank DESC
            LIMIT 1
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
