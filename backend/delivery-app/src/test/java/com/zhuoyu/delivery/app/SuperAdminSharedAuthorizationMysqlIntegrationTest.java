package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.core.project.repository.ProjectAccessRepository;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.repository.JdbcUnifiedSessionRevocationRepository;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class SuperAdminSharedAuthorizationMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "SUPER_ADMIN_TEST_URL", matches = ".+")
    void systemGrantCoversCurrentAndFutureProjectsWithoutOverwritingManualGrant() {
        String url = requiredEnvironment("SUPER_ADMIN_TEST_URL");
        String username = requiredEnvironment("SUPER_ADMIN_TEST_USERNAME");
        String password = requiredEnvironment("SUPER_ADMIN_TEST_PASSWORD");
        Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();

        var dataSource = new DriverManagerDataSource(url, username, password);
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var systemRoles = new SystemRoleApplicationService(
            new SystemRoleRepository(jdbc),
            new UnifiedSessionRevocationService(
                new JdbcUnifiedSessionRevocationRepository(jdbc)
            ),
            new AuthorizationMutationLockService(
                new JdbcAuthorizationMutationLockRepository(jdbc)
            )
        );
        var projectAccess = new ProjectAccessRepository(jdbc);
        var employees = new EmployeeManagementRepository(jdbc);

        assertThat(systemRoles.listSystemRoleCodes(1L)).containsExactly("SUPER_ADMIN");
        assertThat(projectIds(projectAccess, 1L)).containsExactly(1L, 2L);

        systemRoles.updateSuperAdmin(1L, 2L, true, true);
        jdbc.update("""
            UPDATE core_users
            SET username = 'renamed.employee'
            WHERE id = 2
            """, new MapSqlParameterSource());
        assertThat(systemRoles.isSuperAdmin(2L)).isTrue();
        assertThat(projectIds(projectAccess, 2L)).containsExactly(1L, 2L);

        jdbc.update("""
            INSERT INTO core_projects (
                code, name, industry_type, status, asset_status, created_by, updated_by
            ) VALUES (
                'SUPER-ADMIN-FUTURE', '新增项目', 'BUILDING_MEP',
                'ACTIVE', 'ACTIVE', 1, 1
            )
            """, new MapSqlParameterSource());
        Long futureProjectId = jdbc.getJdbcTemplate().queryForObject(
            "SELECT id FROM core_projects WHERE code = 'SUPER-ADMIN-FUTURE'",
            Long.class
        );
        systemRoles.grantActiveSuperAdminsToProject(futureProjectId, 1L);
        assertThat(projectIds(projectAccess, 2L))
            .containsExactly(1L, 2L, futureProjectId);

        long authVersionAfterGrant = authVersion(jdbc, 2L);
        insertMobileSession(jdbc, 2L, authVersionAfterGrant);
        insertCollaborationLobbySession(jdbc, 2L);

        systemRoles.updateSuperAdmin(1L, 2L, false, true);

        assertThat(systemRoles.listSystemRoleCodes(2L)).isEmpty();
        assertThat(authVersion(jdbc, 2L)).isEqualTo(authVersionAfterGrant + 1);
        assertThat(mobileSessionStatus(jdbc, 2L)).isEqualTo("REVOKED");
        assertThat(collaborationLobbySessionStatus(jdbc, 2L)).isEqualTo("REVOKED");
        assertThat(projectIds(projectAccess, 2L)).containsExactly(1L);
        assertThat(employees.findProjectRoleAssignments(2L))
            .extracting("projectId")
            .containsExactly(1L);
        assertThat(activeProjectGrantCount(jdbc, 2L, "SYSTEM_SUPER_ADMIN")).isZero();
        assertThat(activeProjectGrantCount(jdbc, 2L, "MANUAL")).isEqualTo(1);
    }

    private static List<Long> projectIds(ProjectAccessRepository repository, Long userId) {
        return repository.findAccessibleProjects(userId).stream()
            .map(project -> project.id())
            .toList();
    }

    private static long authVersion(NamedParameterJdbcTemplate jdbc, Long userId) {
        Long version = jdbc.queryForObject("""
            SELECT auth_version
            FROM core_users
            WHERE id = :userId
            """, new MapSqlParameterSource("userId", userId), Long.class);
        return version == null ? 0 : version;
    }

    private static void insertMobileSession(
        NamedParameterJdbcTemplate jdbc,
        Long userId,
        long authVersion
    ) {
        jdbc.update("""
            INSERT INTO mobile_device_sessions (
                user_id, user_auth_version, device_id, platform,
                access_token_hash, refresh_token_hash,
                access_expires_at, refresh_expires_at, status
            ) VALUES (
                :userId, :authVersion, 'candidate-device', 'IOS',
                :accessHash, :refreshHash,
                DATE_ADD(NOW(), INTERVAL 5 MINUTE),
                DATE_ADD(NOW(), INTERVAL 1 DAY),
                'ACTIVE'
            )
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("authVersion", authVersion)
            .addValue("accessHash", "a".repeat(43))
            .addValue("refreshHash", "b".repeat(43)));
    }

    private static String mobileSessionStatus(
        NamedParameterJdbcTemplate jdbc,
        Long userId
    ) {
        return jdbc.queryForObject("""
            SELECT status
            FROM mobile_device_sessions
            WHERE user_id = :userId
            """, new MapSqlParameterSource("userId", userId), String.class);
    }

    private static void insertCollaborationLobbySession(
        NamedParameterJdbcTemplate jdbc,
        Long userId
    ) {
        jdbc.update("""
            INSERT INTO collab_lobby_sessions (
                token_hash, user_id, status, expires_at
            ) VALUES (
                :tokenHash, :userId, 'ACTIVE', DATE_ADD(NOW(), INTERVAL 1 HOUR)
            )
            """, new MapSqlParameterSource()
            .addValue("tokenHash", "c".repeat(43))
            .addValue("userId", userId));
    }

    private static String collaborationLobbySessionStatus(
        NamedParameterJdbcTemplate jdbc,
        Long userId
    ) {
        return jdbc.queryForObject("""
            SELECT status
            FROM collab_lobby_sessions
            WHERE user_id = :userId
            """, new MapSqlParameterSource("userId", userId), String.class);
    }

    private static int activeProjectGrantCount(
        NamedParameterJdbcTemplate jdbc,
        Long userId,
        String grantSource
    ) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_project_roles
            WHERE user_id = :userId
              AND grant_source = :grantSource
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("grantSource", grantSource), Integer.class);
        return count == null ? 0 : count;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
