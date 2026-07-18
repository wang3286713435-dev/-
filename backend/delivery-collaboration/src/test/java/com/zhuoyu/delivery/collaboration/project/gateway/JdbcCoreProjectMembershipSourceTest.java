package com.zhuoyu.delivery.collaboration.project.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcCoreProjectMembershipSourceTest {

    private JdbcCoreProjectMembershipSource source;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                status VARCHAR(16) NOT NULL,
                asset_status VARCHAR(16),
                deleted INT NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE core_users (
                id BIGINT PRIMARY KEY,
                status VARCHAR(16) NOT NULL,
                account_type VARCHAR(32) NOT NULL,
                deleted INT NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE core_roles (
                id BIGINT PRIMARY KEY,
                code VARCHAR(64) NOT NULL,
                deleted INT NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE core_user_project_roles (
                user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                deleted INT NOT NULL
            )
            """);
        jdbc.update("INSERT INTO core_projects VALUES (503, 'ACTIVE', 'ACTIVE', 0), (504, 'ACTIVE', 'ACTIVE', 0)");
        jdbc.update("INSERT INTO core_users VALUES (7, 'ACTIVE', 'COMPANY', 0), (8, 'ACTIVE', 'COMPANY', 0), (9, 'DISABLED', 'COMPANY', 0), (10, 'ACTIVE', 'COLLAB_EXTERNAL', 0)");
        jdbc.update("INSERT INTO core_roles VALUES (1, 'PROJECT_ADMIN', 0), (2, 'DELIVERY_ENGINEER', 0), (3, 'PROJECT_VIEWER', 0)");
        jdbc.update("""
            INSERT INTO core_user_project_roles VALUES
                (7, 503, 1, 0),
                (8, 503, 3, 0),
                (8, 504, 1, 0),
                (9, 503, 1, 0),
                (10, 503, 1, 0),
                (7, 503, 2, 1)
            """);
        source = new JdbcCoreProjectMembershipSource(new NamedParameterJdbcTemplate(dataSource));
    }

    @Test
    void readsOnlyActiveCompanyMembersAndRolesFromTheRequestedProject() {
        assertThat(source.findActiveProjectMembers(503L)).containsExactly(
            new CoreProjectMemberRole(7L, "PROJECT_ADMIN"),
            new CoreProjectMemberRole(8L, "PROJECT_VIEWER")
        );
        assertThat(source.isActiveProjectAdmin(503L, 7L)).isTrue();
        assertThat(source.isActiveProjectAdmin(503L, 8L)).isFalse();
        assertThat(source.isActiveProjectAdmin(504L, 8L)).isTrue();
    }

    @Test
    void grantsProjectAccessToAnyActiveCompanyMemberOnlyWithinTheRequestedProject() {
        assertThat(source.hasActiveProjectAccess(503L, 7L)).isTrue();
        assertThat(source.hasActiveProjectAccess(503L, 8L)).isTrue();
        assertThat(source.hasActiveProjectAccess(503L, 9L)).isFalse();
        assertThat(source.hasActiveProjectAccess(503L, 10L)).isFalse();
        assertThat(source.hasActiveProjectAccess(504L, 7L)).isFalse();
    }

    @Test
    void readsOneActiveCompanyMembersRolesWithinTheRequestedProject() {
        assertThat(source.findActiveProjectMemberRoles(503L, 7L))
            .containsExactly("PROJECT_ADMIN");
        assertThat(source.findActiveProjectMemberRoles(503L, 8L))
            .containsExactly("PROJECT_VIEWER");
        assertThat(source.findActiveProjectMemberRoles(504L, 8L))
            .containsExactly("PROJECT_ADMIN");
        assertThat(source.findActiveProjectMemberRoles(503L, 9L)).isEmpty();
    }
}
