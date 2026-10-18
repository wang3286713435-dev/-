package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class BimLwV2V83RolloutAdmissionMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V83_FRESH_URL", matches = ".+")
    void freshDatabaseMigratesToV83WithAllRolloutConstraints() throws Exception {
        String url = required("BIM_LW_V83_FRESH_URL");

        migrate(url, "83");

        assertSchema(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BIM_LW_V83_UPGRADE_URL", matches = ".+")
    void v81DatabaseUpgradesToV83WithoutChangingEarlierChecksums()
        throws Exception {
        String url = required("BIM_LW_V83_UPGRADE_URL");
        migrate(url, "81");
        String earlierChecksums = queryString(url, """
            SELECT GROUP_CONCAT(CONCAT(version, ':', checksum)
                ORDER BY CAST(version AS UNSIGNED) SEPARATOR ',')
            FROM flyway_schema_history
            WHERE version BETWEEN '67' AND '81' AND success = 1
            """);

        migrate(url, "83");

        assertSchema(url);
        assertThat(queryString(url, """
            SELECT GROUP_CONCAT(CONCAT(version, ':', checksum)
                ORDER BY CAST(version AS UNSIGNED) SEPARATOR ',')
            FROM flyway_schema_history
            WHERE version BETWEEN '67' AND '81' AND success = 1
            """)).isEqualTo(earlierChecksums);
    }

    private static void assertSchema(String url) throws Exception {
        assertThat(queryString(url, """
            SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
            FROM flyway_schema_history WHERE version IS NOT NULL
            """)).isEqualTo("83:0");
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name IN (
                'visualization_bim_lw_rollout_cohorts',
                'visualization_bim_lw_rollout_cohort_projects',
                'visualization_bim_lw_rollout_admissions',
                'visualization_bim_lw_rollout_decisions'
              )
            """)).isEqualTo(4L);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE()
              AND constraint_name IN (
                'fk_bim_lw_rollout_admission_project_allowlist',
                'fk_bim_lw_rollout_admission_job'
              )
            """)).isEqualTo(2L);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_lw_rollout_decisions'
              AND index_name IN (
                'uk_bim_lw_rollout_decision_event',
                'uk_bim_lw_rollout_decision_idempotency'
              )
              AND seq_in_index = 1
            """)).isEqualTo(2L);
    }

    private static void migrate(String url, String target) {
        Flyway.configure()
            .dataSource(url, required("BIM_LW_V83_TEST_USERNAME"),
                required("BIM_LW_V83_TEST_PASSWORD"))
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static long queryLong(String url, String sql) throws Exception {
        try (
            Connection connection = connection(url);
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private static String queryString(String url, String sql) throws Exception {
        try (
            Connection connection = connection(url);
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }

    private static Connection connection(String url) throws Exception {
        return DriverManager.getConnection(
            url,
            required("BIM_LW_V83_TEST_USERNAME"),
            required("BIM_LW_V83_TEST_PASSWORD")
        );
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
