package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ProjectMemberBatchAuthorizationMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(
        named = "PROJECT_MEMBER_BATCH_AUTH_TEST_URL",
        matches = ".+"
    )
    void realMysqlEnforcesAccountProjectRolePermissionScopeAndSuperAdminBoundaries() {
        String url = requiredEnvironment("PROJECT_MEMBER_BATCH_AUTH_TEST_URL");
        String username = requiredEnvironment("PROJECT_MEMBER_BATCH_AUTH_TEST_USERNAME");
        String password = requiredEnvironment("PROJECT_MEMBER_BATCH_AUTH_TEST_PASSWORD");
        Flyway.configure()
            .dataSource(url, username, password)
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();

        var dataSource = new DriverManagerDataSource(url, username, password);
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var repository = new PermissionRepository(jdbc);

        assertThat(allowed(repository, "PROJECT")).containsExactly(1L, 2L);

        update(jdbc, """
            UPDATE core_user_project_roles
            SET deleted = 1
            WHERE user_id = 1 AND project_id = 1
            """);
        assertThat(allowed(repository, "PROJECT")).containsExactly(1L, 2L);

        update(jdbc, "UPDATE core_users SET status = 'DISABLED' WHERE id = 2");
        assertThat(allowed(repository, "PROJECT")).containsExactly(1L);

        update(jdbc, "UPDATE core_users SET status = 'ACTIVE' WHERE id = 2");
        update(jdbc, """
            UPDATE core_user_project_roles
            SET deleted = 1
            WHERE user_id = 2 AND project_id = 1
            """);
        assertThat(allowed(repository, "PROJECT")).containsExactly(1L);

        update(jdbc, """
            UPDATE core_user_project_roles
            SET deleted = 0
            WHERE user_id = 2 AND project_id = 1
            """);
        update(jdbc, """
            UPDATE core_roles
            SET template_status = 'DISABLED'
            WHERE id = 2
            """);
        assertThat(allowed(repository, "PROJECT")).containsExactly(1L);

        update(jdbc, """
            UPDATE core_roles
            SET template_status = 'ACTIVE'
            WHERE id = 2
            """);
        update(jdbc, """
            UPDATE core_role_permissions assignment
            JOIN core_permissions permission
              ON permission.id = assignment.permission_id
            SET assignment.deleted = 1
            WHERE assignment.role_id = 2
              AND permission.code = 'CHAT:VIEW:PROJECT'
            """);
        assertThat(allowed(repository, "PROJECT")).containsExactly(1L);

        update(jdbc, """
            UPDATE core_role_permissions assignment
            JOIN core_permissions permission
              ON permission.id = assignment.permission_id
            SET assignment.deleted = 0,
                assignment.data_scope = 'SELF'
            WHERE assignment.role_id = 2
              AND permission.code = 'CHAT:VIEW:PROJECT'
            """);
        assertThat(allowed(repository, "PROJECT")).containsExactly(1L);
        assertThat(allowed(repository, "SELF")).containsExactly(1L, 2L);

        update(jdbc, """
            UPDATE core_projects
            SET asset_status = 'ARCHIVED'
            WHERE id = 1
            """);
        assertThat(allowed(repository, "SELF")).isEmpty();
    }

    private static List<Long> allowed(
        PermissionRepository repository,
        String requestedScope
    ) {
        return repository.findAllowedUserIdsForProject(
            1L,
            List.of(1L, 2L),
            "CHAT:VIEW:PROJECT",
            requestedScope
        );
    }

    private static void update(
        NamedParameterJdbcTemplate jdbc,
        String sql
    ) {
        jdbc.update(sql, new MapSqlParameterSource());
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
