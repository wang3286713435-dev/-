package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CollaborationFileManagerM1V97MysqlIntegrationTest {

    private static final String M1_ROLES = """
        'PROJECT_OWNER', 'DISCIPLINE_LEAD', 'PARTICIPANT',
        'REVIEWER', 'DOCUMENT_CONTROLLER', 'BIM_LEAD'
        """;

    private static final String M1_ACTIONS = """
        'CREATE_DIR', 'UPLOAD', 'UPLOAD_VERSION', 'COPY',
        'MOVE', 'RENAME', 'TRASH', 'RESTORE'
        """;

    private static final List<String> M1_ROLE_CODES = List.of(
        "PROJECT_OWNER", "DISCIPLINE_LEAD", "PARTICIPANT",
        "REVIEWER", "DOCUMENT_CONTROLLER", "BIM_LEAD"
    );

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_FILE_M1_V97_FRESH_URL", matches = ".+")
    void freshV1ToV97AddsCheckedVersionsAndCoexistingUpdateTriggers() {
        MysqlFixture fixture = fixture("COLLAB_FILE_M1_V97_FRESH_URL");
        migrate(fixture, "97");
        JdbcTemplate jdbc = fixture.jdbc();

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("97");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name IN (
                  'data_nas_directory_records',
                  'data_nas_quarantine_records'
              )
              AND column_name = 'row_version'
              AND data_type = 'bigint'
              AND is_nullable = 'NO'
              AND column_default = '0'
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.check_constraints
            WHERE constraint_schema = DATABASE()
              AND constraint_name IN (
                  'chk_nas_directory_row_version',
                  'chk_nas_quarantine_row_version'
              )
              AND check_clause LIKE '%row_version%>=%0%'
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.triggers
            WHERE trigger_schema = DATABASE()
              AND action_timing = 'BEFORE'
              AND event_manipulation = 'UPDATE'
              AND trigger_name IN (
                  'trg_v82_directory_identity_immutable',
                  'trg_v97_directory_row_version',
                  'trg_v97_quarantine_row_version'
              )
            """)).isEqualTo(3);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'data_nas_operation_records'
              AND column_name IN ('command_idempotency_key', 'command_request_hash')
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(DISTINCT index_name)
            FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'data_nas_operation_records'
              AND index_name = 'uq_nas_operation_actor_idempotency'
              AND non_unique = 0
            """)).isEqualTo(1);

        assertDirectoryVersionIncrementsOnEveryUpdate(jdbc);
        assertQuarantineVersionIncrementsOnEveryUpdate(jdbc);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "COLLAB_FILE_M1_V97_UPGRADE_URL", matches = ".+")
    void v96ToV97GrantsOnlyExactEligibleRolesWithoutUnrelatedWidening() {
        MysqlFixture fixture = fixture("COLLAB_FILE_M1_V97_UPGRADE_URL");
        migrate(fixture, "96");
        JdbcTemplate jdbc = fixture.jdbc();
        installRoleFixtures(jdbc);

        int coreGrantsBefore = requiredInt(jdbc, "SELECT COUNT(*) FROM core_role_permissions");
        int projectAssignmentsBefore = requiredInt(jdbc, "SELECT COUNT(*) FROM core_user_project_roles");

        migrate(fixture, "97");

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("97");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_role_permissions grant_row
            JOIN collab_roles role
              ON role.project_id = grant_row.project_id
             AND role.id = grant_row.role_id
            WHERE role.project_id = (SELECT MIN(id) FROM core_projects)
              AND role.code IN (%s)
              AND grant_row.module_code = 'FILE'
              AND grant_row.action_code IN (%s)
              AND grant_row.data_scope = 'PROJECT'
            """.formatted(M1_ROLES, M1_ACTIONS))).isEqualTo(48);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(DISTINCT CONCAT(role.id, ':', grant_row.action_code))
            FROM collab_role_permissions grant_row
            JOIN collab_roles role
              ON role.project_id = grant_row.project_id
             AND role.id = grant_row.role_id
            WHERE role.project_id = (SELECT MIN(id) FROM core_projects)
              AND role.code IN (%s)
              AND grant_row.module_code = 'FILE'
              AND grant_row.action_code IN (%s)
            """.formatted(M1_ROLES, M1_ACTIONS))).isEqualTo(48);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_role_permissions grant_row
            JOIN collab_roles role
              ON role.project_id = grant_row.project_id
             AND role.id = grant_row.role_id
            WHERE role.code IN ('OBSERVER', 'EXTERNAL_PARTICIPANT', 'LEGACY_INTERNAL')
              AND grant_row.module_code = 'FILE'
              AND grant_row.action_code IN (%s)
            """.formatted(M1_ACTIONS))).isZero();
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_role_permissions grant_row
            JOIN collab_roles role
              ON role.project_id = grant_row.project_id
             AND role.id = grant_row.role_id
            WHERE role.status = 'DISABLED'
              AND role.code = 'PROJECT_OWNER'
              AND grant_row.module_code = 'FILE'
              AND grant_row.action_code IN (%s)
            """.formatted(M1_ACTIONS))).isZero();
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_role_permissions grant_row
            JOIN collab_roles role
              ON role.project_id = grant_row.project_id
             AND role.id = grant_row.role_id
            WHERE role.role_type = 'CUSTOM'
              AND role.code = 'CUSTOM_FILE_MANAGER'
              AND grant_row.module_code = 'FILE'
              AND grant_row.action_code = 'COPY'
              AND grant_row.data_scope = 'SELF'
            """)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_role_permissions
            WHERE module_code = 'FILE'
              AND action_code IN ('SWITCH_CURRENT', 'ZIP')
            """)).isZero();
        assertThat(requiredInt(jdbc, "SELECT COUNT(*) FROM core_role_permissions"))
            .isEqualTo(coreGrantsBefore);
        assertThat(requiredInt(jdbc, "SELECT COUNT(*) FROM core_user_project_roles"))
            .isEqualTo(projectAssignmentsBefore);
    }

    private static void installRoleFixtures(JdbcTemplate jdbc) {
        List<Long> projectIds = jdbc.queryForList(
            "SELECT id FROM core_projects ORDER BY id LIMIT 2",
            Long.class
        );
        assertThat(projectIds).hasSize(2);
        long activeProjectId = projectIds.get(0);
        long disabledProjectId = projectIds.get(1);
        long userId = requiredLong(jdbc, "SELECT MIN(id) FROM core_users");

        M1_ROLE_CODES.forEach(code -> insertRole(
            jdbc, activeProjectId, code, "SYSTEM", "ACTIVE", userId
        ));
        insertRole(jdbc, activeProjectId, "OBSERVER", "SYSTEM", "ACTIVE", userId);
        insertRole(jdbc, activeProjectId, "EXTERNAL_PARTICIPANT", "SYSTEM", "ACTIVE", userId);
        insertRole(jdbc, activeProjectId, "LEGACY_INTERNAL", "SYSTEM", "ACTIVE", userId);
        insertRole(jdbc, activeProjectId, "CUSTOM_FILE_MANAGER", "CUSTOM", "ACTIVE", userId);
        insertRole(jdbc, disabledProjectId, "PROJECT_OWNER", "SYSTEM", "DISABLED", userId);

        insertGrant(jdbc, activeProjectId, "PARTICIPANT", "CREATE_DIR", "SELF", userId);
        insertGrant(jdbc, activeProjectId, "CUSTOM_FILE_MANAGER", "COPY", "SELF", userId);
    }

    private static void insertRole(
        JdbcTemplate jdbc,
        long projectId,
        String code,
        String roleType,
        String status,
        long userId
    ) {
        jdbc.update("""
            INSERT INTO collab_roles (
                project_id, code, name, description,
                role_type, status, created_by
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """, projectId, code, code, "V97 isolated fixture", roleType, status, userId);
    }

    private static void insertGrant(
        JdbcTemplate jdbc,
        long projectId,
        String roleCode,
        String actionCode,
        String dataScope,
        long userId
    ) {
        jdbc.update("""
            INSERT INTO collab_role_permissions (
                project_id, role_id, module_code, action_code, data_scope, created_by
            )
            SELECT project_id, id, 'FILE', ?, ?, ?
            FROM collab_roles
            WHERE project_id = ? AND code = ?
            """, actionCode, dataScope, userId, projectId, roleCode);
    }

    private static void assertDirectoryVersionIncrementsOnEveryUpdate(JdbcTemplate jdbc) {
        long directoryId = requiredLong(jdbc, "SELECT MIN(id) FROM data_nas_directory_records");
        long before = requiredLong(jdbc,
            "SELECT row_version FROM data_nas_directory_records WHERE id = " + directoryId);

        jdbc.update(
            "UPDATE data_nas_directory_records SET display_name = display_name WHERE id = ?",
            directoryId
        );
        assertThat(requiredLong(jdbc,
            "SELECT row_version FROM data_nas_directory_records WHERE id = " + directoryId))
            .isEqualTo(before + 1);

        jdbc.update(
            "UPDATE data_nas_directory_records SET row_version = 999 WHERE id = ?",
            directoryId
        );
        assertThat(requiredLong(jdbc,
            "SELECT row_version FROM data_nas_directory_records WHERE id = " + directoryId))
            .isEqualTo(before + 2);
    }

    private static void assertQuarantineVersionIncrementsOnEveryUpdate(JdbcTemplate jdbc) {
        long projectId = requiredLong(jdbc, "SELECT MIN(id) FROM core_projects");
        jdbc.update("""
            INSERT INTO data_nas_quarantine_records (
                project_id, target_type, original_relative_path,
                quarantine_relative_path, display_name, status, quarantine_until
            ) VALUES (?, 'DIRECTORY', 'v97-original', 'v97-quarantine',
                      'v97-quarantine', 'QUARANTINED', CURRENT_TIMESTAMP + INTERVAL 1 DAY)
            """, projectId);
        long quarantineId = requiredLong(jdbc,
            "SELECT id FROM data_nas_quarantine_records WHERE display_name = 'v97-quarantine'");

        assertThat(requiredLong(jdbc,
            "SELECT row_version FROM data_nas_quarantine_records WHERE id = " + quarantineId))
            .isZero();
        jdbc.update(
            "UPDATE data_nas_quarantine_records SET reason = 'checked' WHERE id = ?",
            quarantineId
        );
        assertThat(requiredLong(jdbc,
            "SELECT row_version FROM data_nas_quarantine_records WHERE id = " + quarantineId))
            .isEqualTo(1);
        jdbc.update(
            "UPDATE data_nas_quarantine_records SET row_version = 999 WHERE id = ?",
            quarantineId
        );
        assertThat(requiredLong(jdbc,
            "SELECT row_version FROM data_nas_quarantine_records WHERE id = " + quarantineId))
            .isEqualTo(2);

        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO data_nas_quarantine_records (
                project_id, target_type, original_relative_path,
                quarantine_relative_path, display_name, status,
                quarantine_until, row_version
            ) VALUES (?, 'DIRECTORY', 'v97-invalid', 'v97-invalid',
                      'v97-invalid', 'QUARANTINED',
                      CURRENT_TIMESTAMP + INTERVAL 1 DAY, -1)
            """, projectId)).isInstanceOf(DataAccessException.class);
    }

    private static MysqlFixture fixture(String urlName) {
        return new MysqlFixture(
            requiredEnvironment(urlName),
            requiredEnvironment("COLLAB_FILE_M1_V97_TEST_USERNAME"),
            requiredEnvironment("COLLAB_FILE_M1_V97_TEST_PASSWORD")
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

    private static long requiredLong(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        if (value == null) {
            throw new IllegalStateException("Expected a numeric result");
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
