package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class UnifiedFileCommandV90MysqlIntegrationTest {

    private static final String FILE_ACTIONS = """
        'FILE:CREATE_DIR', 'FILE:COPY', 'FILE:MOVE', 'FILE:RENAME',
        'FILE:SWITCH_CURRENT', 'FILE:TRASH', 'FILE:RESTORE', 'FILE:ZIP'
        """;

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIFIED_FILE_V90_FRESH_URL", matches = ".+")
    void freshV1ToV90CreatesExactActionsAndInheritsOnlyManagedFileRoles() {
        MysqlFixture fixture = fixture("UNIFIED_FILE_V90_FRESH_URL");
        migrate(fixture, "90");
        assertUnifiedPermissions(fixture.jdbc());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "UNIFIED_FILE_V90_UPGRADE_URL", matches = ".+")
    void v89ToV90PreservesUploadPermissionsAndAddsCommandPermissions() {
        MysqlFixture fixture = fixture("UNIFIED_FILE_V90_UPGRADE_URL");
        migrate(fixture, "89");
        JdbcTemplate jdbc = fixture.jdbc();
        int uploadGrantCount = requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions assignment
            JOIN core_permissions permission ON permission.id = assignment.permission_id
            WHERE permission.code IN ('FILE:UPLOAD', 'FILE:UPLOAD_VERSION')
              AND assignment.deleted = 0
            """);

        migrate(fixture, "90");

        assertUnifiedPermissions(jdbc);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions assignment
            JOIN core_permissions permission ON permission.id = assignment.permission_id
            WHERE permission.code IN ('FILE:UPLOAD', 'FILE:UPLOAD_VERSION')
              AND assignment.deleted = 0
            """)).isEqualTo(uploadGrantCount);
    }

    private static void assertUnifiedPermissions(JdbcTemplate jdbc) {
        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("90");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_permissions
            WHERE code IN (%s) AND deleted = 0
            """.formatted(FILE_ACTIONS))).isEqualTo(8);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions file_manage
            JOIN core_permissions managed_permission
              ON managed_permission.id = file_manage.permission_id
             AND managed_permission.code = 'DATA_STEWARD_FILE_MANAGE'
             AND managed_permission.deleted = 0
            WHERE file_manage.deleted = 0
              AND EXISTS (
                  SELECT 1
                  FROM core_permissions action_permission
                  WHERE action_permission.code IN (%s)
                    AND action_permission.deleted = 0
                    AND NOT EXISTS (
                        SELECT 1
                        FROM core_role_permissions action_grant
                        WHERE action_grant.role_id = file_manage.role_id
                          AND action_grant.permission_id = action_permission.id
                          AND action_grant.deleted = 0
                          AND action_grant.data_scope = file_manage.data_scope
                    )
              )
            """.formatted(FILE_ACTIONS))).isZero();
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            requiredEnvironment(urlName),
            requiredEnvironment("UNIFIED_FILE_V90_TEST_USERNAME"),
            requiredEnvironment("UNIFIED_FILE_V90_TEST_PASSWORD")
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
