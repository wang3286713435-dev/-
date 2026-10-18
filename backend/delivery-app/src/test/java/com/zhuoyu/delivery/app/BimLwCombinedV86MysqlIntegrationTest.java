package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.app.migration.M3y5a2V60MigrationPreflight;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BimLwCombinedV86MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V86_FRESH_URL",
        matches = ".+"
    )
    void freshV1ToV86CreatesTheCompleteCombinedSchema() throws Exception {
        String url = required("BIM_LW_V86_FRESH_URL");
        preflight(url);
        migrate(url, "86");
        assertCompleteV86(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V86_UPGRADE_URL",
        matches = ".+"
    )
    void formalV85ToV86RunsInStrictMonotonicOrder() throws Exception {
        String url = required("BIM_LW_V86_UPGRADE_URL");
        migrate(url, "85");
        preflight(url);
        migrate(url, "86");
        assertCompleteV86(url);
    }

    private static void assertCompleteV86(String url) throws Exception {
        preflight(url);
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT MAX(CAST(version AS UNSIGNED))
                FROM flyway_schema_history
                WHERE version IS NOT NULL AND success = 1
                """)).isEqualTo(86L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM flyway_schema_history
                WHERE BINARY type = BINARY 'SQL'
                  AND success = 1
                  AND (
                       (version = '81' AND BINARY script = BINARY 'V81__project_role_template_concurrency.sql')
                    OR (version = '82' AND BINARY script = BINARY 'V82__legacy_directory_projection.sql')
                    OR (version = '83' AND BINARY script = BINARY 'V83__bim_lw_v2_rollout_admission.sql')
                    OR (version = '84' AND BINARY script = BINARY 'V84__bim_lw_v2_exact_physical_source_binding.sql')
                    OR (version = '85' AND BINARY script = BINARY 'V85__project_contract_receivables.sql')
                    OR (version = '86' AND BINARY script = BINARY 'V86__bim_lw_v2_local_attempt_cleanup_ledger.sql')
                  )
                """)).isEqualTo(6L);
            assertThat(queryLong(connection, """
                SELECT COUNT(1)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                    'data_legacy_directory_projection_jobs',
                    'visualization_bim_lw_rollout_admissions',
                    'core_project_payment_stages',
                    'visualization_bim_lw_local_attempt_cleanup'
                  )
                """)).isEqualTo(4L);
        }
    }

    private static void preflight(String url) {
        new M3y5a2V60MigrationPreflight().validate(dataSource(url));
    }

    private static void migrate(String url, String target) {
        Flyway.configure()
            .dataSource(dataSource(url))
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(
            url,
            required("BIM_LW_V86_TEST_USERNAME"),
            required("BIM_LW_V86_TEST_PASSWORD")
        );
    }

    private static Connection connection(String url) throws Exception {
        return DriverManager.getConnection(
            url,
            required("BIM_LW_V86_TEST_USERNAME"),
            required("BIM_LW_V86_TEST_PASSWORD")
        );
    }

    private static long queryLong(Connection connection, String sql)
        throws Exception {
        try (
            Statement statement = connection.createStatement();
            ResultSet result = statement.executeQuery(sql)
        ) {
            return result.next() ? result.getLong(1) : 0L;
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
