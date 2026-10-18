package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ProjectDisplayIdentityV87MysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "PROJECT_IDENTITY_V87_FRESH_URL", matches = ".+")
    void freshV1ToV87CreatesSequentialDisplayIdentityAndExactPermissions() {
        MysqlFixture fixture = fixture("PROJECT_IDENTITY_V87_FRESH_URL");
        migrate(fixture, "87");
        JdbcTemplate jdbc = fixture.jdbc();

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("87");
        assertThat(jdbc.queryForList("""
            SELECT project_sequence_no
            FROM core_projects
            WHERE active_project_sequence_no IS NOT NULL
            ORDER BY created_at, id
            """, Integer.class)).containsExactly(1, 2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_project_sequence_assignments
            WHERE assignment_status = 'ACTIVE'
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(DISTINCT role.code)
            FROM core_roles role
            JOIN core_role_permissions grant_row
              ON grant_row.role_id = role.id
             AND grant_row.deleted = 0
             AND grant_row.data_scope = 'PROJECT'
            JOIN core_permissions permission
              ON permission.id = grant_row.permission_id
             AND permission.code = 'CORE_PROJECT_IDENTITY_MANAGE'
             AND permission.deleted = 0
            WHERE role.code IN ('PROJECT_OWNER', 'PROJECT_ADMIN')
              AND role.deleted = 0
            """)).isEqualTo(2);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PROJECT_IDENTITY_V87_UPGRADE_URL", matches = ".+")
    void v86ToV87BackfillsOldestActiveProjectsAndAllowsReleasedSequenceReuse() {
        MysqlFixture fixture = fixture("PROJECT_IDENTITY_V87_UPGRADE_URL");
        migrate(fixture, "86");
        JdbcTemplate jdbc = fixture.jdbc();

        jdbc.update("UPDATE core_projects SET created_at = '2020-01-01 00:00:00' WHERE id = 1");
        jdbc.update("UPDATE core_projects SET created_at = '2021-01-01 00:00:00' WHERE id = 2");
        jdbc.update("""
            INSERT INTO core_projects (
                code, name, industry_type, status, asset_status, created_at, created_by
            ) VALUES (
                'V87-OLDEST', '最早有效项目', 'OTHER', 'ACTIVE', 'ACTIVE',
                '2019-01-01 00:00:00', 1
            )
            """);
        Long oldestProjectId = requiredLong(jdbc,
            "SELECT id FROM core_projects WHERE code = 'V87-OLDEST'");
        jdbc.update("""
            INSERT INTO core_projects (
                code, name, industry_type, status, asset_status, created_at, created_by
            ) VALUES (
                'V87-INACTIVE', '失效项目', 'OTHER', 'INACTIVE', 'ACTIVE',
                '2018-01-01 00:00:00', 1
            )
            """);
        Long inactiveProjectId = requiredLong(jdbc,
            "SELECT id FROM core_projects WHERE code = 'V87-INACTIVE'");

        migrate(fixture, "87");

        assertThat(requiredInt(jdbc,
            "SELECT project_sequence_no FROM core_projects WHERE id = ?", oldestProjectId))
            .isEqualTo(1);
        assertThat(requiredInt(jdbc,
            "SELECT project_sequence_no FROM core_projects WHERE id = 1"))
            .isEqualTo(2);
        assertThat(requiredInt(jdbc,
            "SELECT project_sequence_no FROM core_projects WHERE id = 2"))
            .isEqualTo(3);
        assertThat(nullableInt(jdbc,
            "SELECT project_sequence_no FROM core_projects WHERE id = ?", inactiveProjectId))
            .isNull();

        jdbc.update("""
            UPDATE core_projects
            SET status = 'INACTIVE', asset_status = 'ARCHIVED', deleted = 1
            WHERE id = ?
            """, oldestProjectId);
        jdbc.update("""
            UPDATE core_project_sequence_assignments
            SET assignment_status = 'RELEASED',
                released_at = CURRENT_TIMESTAMP(6),
                released_by = 1
            WHERE project_id = ? AND assignment_status = 'ACTIVE'
            """, oldestProjectId);
        jdbc.update("""
            UPDATE core_projects
            SET project_sequence_no = NULL
            WHERE id = ?
            """, oldestProjectId);
        jdbc.update("""
            INSERT INTO core_projects (
                code, project_sequence_no, project_code_prefix, name,
                industry_type, status, asset_status, created_by
            ) VALUES (
                'V87-REUSED', 1, 'QH', '复用顺位项目',
                'OTHER', 'ACTIVE', 'ACTIVE', 1
            )
            """);
        Long reusedProjectId = requiredLong(jdbc,
            "SELECT id FROM core_projects WHERE code = 'V87-REUSED'");
        jdbc.update("""
            INSERT INTO core_project_sequence_assignments (
                project_id, assignment_version, sequence_no,
                assignment_status, created_by
            ) VALUES (?, 1, 1, 'ACTIVE', 1)
            """, reusedProjectId);

        assertThat(requiredString(jdbc, """
            SELECT CONCAT(project_code_prefix, '-', project_sequence_no)
            FROM core_projects WHERE id = ?
            """, reusedProjectId)).isEqualTo("QH-1");
        assertThat(nullableInt(jdbc,
            "SELECT project_sequence_no FROM core_projects WHERE id = ?", oldestProjectId))
            .isNull();
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO core_projects (
                code, project_sequence_no, name, industry_type,
                status, asset_status, created_by
            ) VALUES ('V87-DUPLICATE', 1, '重复顺位', 'OTHER', 'ACTIVE', 'ACTIVE', 1)
            """))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO core_project_sequence_assignments (
                project_id, assignment_version, sequence_no,
                assignment_status, created_by
            ) VALUES (1, 2, 1, 'ACTIVE', 1)
            """))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("87");
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            requiredEnvironment(urlName),
            requiredEnvironment("PROJECT_IDENTITY_V87_TEST_USERNAME"),
            requiredEnvironment("PROJECT_IDENTITY_V87_TEST_PASSWORD")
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

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required integer is missing");
        }
        return value;
    }

    private static Integer nullableInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Integer.class, arguments);
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required long is missing");
        }
        return value;
    }

    private static String requiredString(JdbcTemplate jdbc, String sql, Object... arguments) {
        String value = jdbc.queryForObject(sql, String.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required string is missing");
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
