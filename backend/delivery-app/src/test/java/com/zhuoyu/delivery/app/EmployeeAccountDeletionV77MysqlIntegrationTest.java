package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class EmployeeAccountDeletionV77MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "EMPLOYEE_ACCOUNT_V77_FRESH_URL", matches = ".+")
    void freshV1ToV77AllowsDeleteAndRecreateWithoutRestoringTheOldIdentity() {
        MysqlFixture fixture = fixture("EMPLOYEE_ACCOUNT_V77_FRESH_URL");
        migrate(fixture, "77");
        JdbcTemplate jdbc = fixture.jdbc();
        EmployeeManagementRepository repository = fixture.repository();

        Long deletedUserId = repository.insertEmployee(
            "recreate.employee",
            "18900000001",
            "{noop}old-password",
            "待删除员工",
            "交付部",
            null,
            1L
        );
        repository.softDeleteUser(deletedUserId, 1L);

        Long recreatedUserId = repository.insertEmployee(
            "recreate.employee",
            "18900000001",
            "{noop}new-password",
            "重新创建员工",
            "BIM 部",
            null,
            1L
        );

        assertThat(recreatedUserId).isNotEqualTo(deletedUserId);
        assertThat(requiredLong(jdbc,
            "SELECT delete_token FROM core_users WHERE id = ?", deletedUserId))
            .isEqualTo(deletedUserId);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM core_users
            WHERE id = ? AND deleted = 1
              AND username = 'recreate.employee'
              AND phone_number = '18900000001'
            """, deletedUserId)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM core_user_project_roles
            WHERE user_id = ? AND deleted = 0
            """, recreatedUserId)).isZero();
        assertThatThrownBy(() -> repository.insertEmployee(
            "recreate.employee",
            "18900000002",
            "{noop}duplicate",
            "重复账号",
            null,
            null,
            1L
        )).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> repository.insertEmployee(
            "another.employee",
            "18900000001",
            "{noop}duplicate",
            "重复手机号",
            null,
            null,
            1L
        )).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update("""
            UPDATE core_users SET delete_token = 99 WHERE id = ?
            """, recreatedUserId)).hasMessageContaining("chk_core_users_delete_token");
        assertThatThrownBy(() -> jdbc.update("""
            UPDATE core_users SET delete_token = 0 WHERE id = ?
            """, deletedUserId)).hasMessageContaining("chk_core_users_delete_token");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EMPLOYEE_ACCOUNT_V77_UPGRADE_URL", matches = ".+")
    void v76UpgradeBackfillsExistingDeletedUsersWithoutChangingTheirIdentity() {
        MysqlFixture fixture = fixture("EMPLOYEE_ACCOUNT_V77_UPGRADE_URL");
        migrate(fixture, "76");
        JdbcTemplate jdbc = fixture.jdbc();
        EmployeeManagementRepository repository = fixture.repository();

        Long deletedUserId = repository.insertEmployee(
            "legacy.deleted",
            "18900000003",
            "{noop}legacy",
            "历史删除员工",
            "项目部",
            null,
            1L
        );
        jdbc.update("""
            UPDATE core_users
            SET status = 'DISABLED', deleted = 1
            WHERE id = ?
            """, deletedUserId);

        migrate(fixture, "77");

        assertThat(requiredLong(jdbc,
            "SELECT delete_token FROM core_users WHERE id = ?", deletedUserId))
            .isEqualTo(deletedUserId);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM core_users
            WHERE id = ? AND username = 'legacy.deleted'
              AND phone_number = '18900000003'
            """, deletedUserId)).isEqualTo(1);
        Long recreatedUserId = repository.insertEmployee(
            "legacy.deleted",
            "18900000003",
            "{noop}replacement",
            "新员工",
            "项目部",
            null,
            1L
        );
        assertThat(recreatedUserId).isNotEqualTo(deletedUserId);
        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("77");
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            requiredEnvironment(urlName),
            requiredEnvironment("EMPLOYEE_ACCOUNT_V77_TEST_USERNAME"),
            requiredEnvironment("EMPLOYEE_ACCOUNT_V77_TEST_PASSWORD")
        );
    }

    private static void migrate(MysqlFixture fixture, String target) {
        Flyway.configure()
            .dataSource(fixture.url(), fixture.username(), fixture.password())
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static String latestSuccessfulVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required integration value is missing");
        }
        return value;
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record MysqlFixture(String url, String username, String password) {

        DriverManagerDataSource dataSource() {
            return new DriverManagerDataSource(url, username, password);
        }

        JdbcTemplate jdbc() {
            return new JdbcTemplate(dataSource());
        }

        EmployeeManagementRepository repository() {
            return new EmployeeManagementRepository(new NamedParameterJdbcTemplate(dataSource()));
        }
    }
}
