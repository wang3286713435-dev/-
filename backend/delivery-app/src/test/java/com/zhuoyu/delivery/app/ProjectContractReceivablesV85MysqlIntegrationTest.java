package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ProjectContractReceivablesV85MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "PROJECT_CONTRACT_V85_FRESH_URL", matches = ".+")
    void freshV1ToV85CreatesTheLedgerPermissionsAndDatabaseGuards() {
        MysqlFixture fixture = fixture("PROJECT_CONTRACT_V85_FRESH_URL");
        migrate(fixture, null);
        JdbcTemplate jdbc = fixture.jdbc();

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("85");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name = 'core_project_payment_stages'
            """)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_permissions
            WHERE code IN ('PROJECT_CONTRACT:VIEW', 'PROJECT_CONTRACT:MANAGE')
              AND deleted = 0
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions assignment
            JOIN core_roles role ON role.id = assignment.role_id
            JOIN core_permissions permission ON permission.id = assignment.permission_id
            WHERE role.code IN ('PROJECT_OWNER', 'PROJECT_ADMIN')
              AND permission.code IN ('PROJECT_CONTRACT:VIEW', 'PROJECT_CONTRACT:MANAGE')
              AND assignment.data_scope = 'PROJECT'
              AND assignment.deleted = 0
            """)).isEqualTo(4);

        jdbc.update("""
            INSERT INTO core_project_business_profiles (
                project_id, contract_amount, received_amount, payment_status
            ) VALUES (1, 1000000.00, 100000.00, 'PARTIAL')
            """);
        jdbc.update("""
            INSERT INTO core_project_payment_stages (
                project_id, stage_no, stage_name, planned_percent, received_percent
            ) VALUES (1, 1, '首付款', 20.00, 10.00)
            """);

        assertThatThrownBy(() -> jdbc.update("""
            UPDATE core_project_business_profiles
            SET payment_reminder_lead_days = 5
            WHERE project_id = 1
            """)).isInstanceOf(Exception.class)
            .hasRootCauseInstanceOf(SQLException.class);
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO core_project_payment_stages (
                project_id, stage_no, stage_name, planned_percent, received_percent
            ) VALUES (1, 2, '进度款', 20.00, 30.00)
            """)).isInstanceOf(Exception.class)
            .hasRootCauseInstanceOf(SQLException.class);
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO core_project_payment_stages (
                project_id, stage_no, stage_name, planned_percent, received_percent
            ) VALUES (1, 1, '重复阶段', 10.00, 0.00)
            """)).isInstanceOf(Exception.class)
            .hasRootCauseInstanceOf(SQLException.class);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PROJECT_CONTRACT_V85_UPGRADE_URL", matches = ".+")
    void v81ToV85PreservesLegacyFinancialSummaryUntilExplicitStageSave() {
        MysqlFixture fixture = fixture("PROJECT_CONTRACT_V85_UPGRADE_URL");
        migrate(fixture, "81");
        JdbcTemplate jdbc = fixture.jdbc();

        jdbc.update("""
            INSERT INTO core_project_business_profiles (
                project_id,
                contract_client_name,
                contract_amount,
                received_amount,
                payment_status,
                expected_payment_date,
                source_payment_progress_percent,
                business_remark,
                stage_payment_summary_json,
                row_version
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                contract_client_name = VALUES(contract_client_name),
                contract_amount = VALUES(contract_amount),
                received_amount = VALUES(received_amount),
                payment_status = VALUES(payment_status),
                expected_payment_date = VALUES(expected_payment_date),
                source_payment_progress_percent = VALUES(source_payment_progress_percent),
                business_remark = VALUES(business_remark),
                stage_payment_summary_json = VALUES(stage_payment_summary_json),
                row_version = VALUES(row_version)
            """,
            1L,
            "历史甲方",
            new BigDecimal("1200000.00"),
            new BigDecimal("360000.00"),
            "PARTIAL",
            "2026-09-01",
            new BigDecimal("30.00"),
            "历史备注",
            "{\"legacy\":true}",
            7L
        );

        migrate(fixture, null);

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("85");
        assertThat(requiredDecimal(jdbc, """
            SELECT contract_amount
            FROM core_project_business_profiles
            WHERE project_id = 1
            """)).isEqualByComparingTo("1200000.00");
        assertThat(requiredDecimal(jdbc, """
            SELECT received_amount
            FROM core_project_business_profiles
            WHERE project_id = 1
            """)).isEqualByComparingTo("360000.00");
        assertThat(requiredInt(jdbc, """
            SELECT payment_reminder_lead_days
            FROM core_project_business_profiles
            WHERE project_id = 1
            """)).isEqualTo(3);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_project_payment_stages
            WHERE project_id = 1 AND deleted = 0
            """)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT stage_payment_summary_json
            FROM core_project_business_profiles
            WHERE project_id = 1
            """, String.class)).isEqualTo("{\"legacy\":true}");
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            requiredEnvironment(urlName),
            requiredEnvironment("PROJECT_CONTRACT_V85_TEST_USERNAME"),
            requiredEnvironment("PROJECT_CONTRACT_V85_TEST_PASSWORD")
        );
    }

    private static void migrate(MysqlFixture fixture, String target) {
        var configuration = Flyway.configure()
            .dataSource(fixture.url(), fixture.username(), fixture.password())
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static String latestSuccessfulVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT version
            FROM flyway_schema_history
            WHERE success = 1
            ORDER BY installed_rank DESC
            LIMIT 1
            """, String.class);
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static BigDecimal requiredDecimal(JdbcTemplate jdbc, String sql) {
        BigDecimal value = jdbc.queryForObject(sql, BigDecimal.class);
        if (value == null) {
            throw new IllegalStateException("Required decimal integration value is missing");
        }
        return value;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record MysqlFixture(String url, String username, String password) {

        JdbcTemplate jdbc() {
            return new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        }
    }
}
