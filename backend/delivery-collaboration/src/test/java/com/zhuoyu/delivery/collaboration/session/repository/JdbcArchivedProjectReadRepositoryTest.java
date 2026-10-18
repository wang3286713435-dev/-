package com.zhuoyu.delivery.collaboration.session.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcArchivedProjectReadRepositoryTest {

    private JdbcTemplate jdbc;
    private JdbcArchivedProjectReadRepository repository;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                code VARCHAR(64) NOT NULL,
                project_sequence_no INT,
                project_code_prefix VARCHAR(64),
                name VARCHAR(255) NOT NULL,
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
                template_status VARCHAR(16) NOT NULL,
                deleted INT NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE core_permissions (
                id BIGINT PRIMARY KEY,
                code VARCHAR(128) NOT NULL,
                deleted INT NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE core_role_permissions (
                role_id BIGINT NOT NULL,
                permission_id BIGINT NOT NULL,
                data_scope VARCHAR(16) NOT NULL,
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
        jdbc.execute("""
            CREATE TABLE collab_project_spaces (
                project_id BIGINT PRIMARY KEY,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_project_members (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                member_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL,
                auth_version BIGINT NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_roles (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(128) NOT NULL,
                description VARCHAR(512),
                role_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_member_roles (
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL
            )
            """);
        jdbc.update("""
            INSERT INTO core_roles (id, template_status, deleted)
            VALUES (3, 'ACTIVE', 0), (4, 'ACTIVE', 0)
            """);
        jdbc.update("""
            INSERT INTO core_permissions (id, code, deleted)
            VALUES (11, 'CHAT:VIEW:PROJECT', 0)
            """);
        jdbc.update("""
            INSERT INTO core_role_permissions (role_id, permission_id, data_scope, deleted)
            VALUES (3, 11, 'PROJECT', 0)
            """);
        jdbc.update("""
            INSERT INTO core_users (id, status, account_type, deleted)
            VALUES (7, 'ACTIVE', 'COMPANY', 0)
            """);
        jdbc.update("""
            INSERT INTO core_user_project_roles (user_id, project_id, role_id, deleted)
            VALUES (7, 503, 3, 0)
            """);
        jdbc.update("""
            INSERT INTO collab_project_spaces (project_id, status)
            VALUES (503, 'ACTIVE')
            """);
        jdbc.update("""
            INSERT INTO collab_project_members (
                id, project_id, user_id, member_type, status, auth_version
            ) VALUES (81, 503, 7, 'INTERNAL', 'ACTIVE', 4)
            """);
        jdbc.update("""
            INSERT INTO collab_roles (
                id, project_id, code, name, description, role_type, status
            ) VALUES (42, 503, 'PARTICIPANT', '参与人', NULL, 'SYSTEM', 'ACTIVE')
            """);
        jdbc.update("""
            INSERT INTO collab_member_roles (project_id, member_id, role_id)
            VALUES (503, 81, 42)
            """);
        repository = new JdbcArchivedProjectReadRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
    }

    @Test
    void recognizesTheRealInactiveArchivedProjectStateForAnInternalMember() {
        jdbc.update("""
            INSERT INTO core_projects (
                id, code, project_sequence_no, project_code_prefix,
                name, status, asset_status, deleted
            ) VALUES (503, 'CTOWER', 3, NULL, 'C塔项目', 'INACTIVE', 'ARCHIVED', 1)
            """);

        assertThat(repository.isArchivedInternalProjectMember(503L, 7L)).isTrue();
        assertThat(repository.findArchivedMessageWorkspace(503L, 7L))
            .hasValueSatisfying(entry -> {
                assertThat(entry.projectId()).isEqualTo(503L);
                assertThat(entry.projectCode()).isEqualTo("3");
                assertThat(entry.projectName()).isEqualTo("C塔项目");
                assertThat(entry.memberId()).isEqualTo(81L);
                assertThat(entry.memberAuthVersion()).isEqualTo(4L);
                assertThat(entry.roleCode()).isEqualTo("PARTICIPANT");
                assertThat(entry.roleName()).isEqualTo("参与人");
            });
    }

    @Test
    void archivedProjectUsesPrefixAndFallsBackToLegacyCode() {
        jdbc.update("""
            INSERT INTO core_projects (
                id, code, project_sequence_no, project_code_prefix,
                name, status, asset_status, deleted
            ) VALUES (503, 'CTOWER', 3, 'CT', 'C塔项目', 'INACTIVE', 'ARCHIVED', 1)
            """);

        assertThat(repository.findArchivedMessageWorkspace(503L, 7L))
            .hasValueSatisfying(entry -> assertThat(entry.projectCode()).isEqualTo("CT-3"));

        jdbc.update("""
            UPDATE core_projects
            SET project_sequence_no = NULL, project_code_prefix = NULL
            WHERE id = 503
            """);

        assertThat(repository.findArchivedMessageWorkspace(503L, 7L))
            .hasValueSatisfying(entry -> assertThat(entry.projectCode()).isEqualTo("CTOWER"));
    }

    @Test
    void rejectsNonArchivedNonDeletedOrUnassignedProjects() {
        jdbc.update("""
            INSERT INTO core_projects (id, code, name, status, asset_status, deleted)
            VALUES (503, 'P503', '项目503', 'ACTIVE', 'ACTIVE', 0),
                   (504, 'P504', '项目504', 'INACTIVE', 'ARCHIVED', 0),
                   (505, 'P505', '项目505', 'INACTIVE', 'ARCHIVED', 1)
            """);

        assertThat(repository.isArchivedInternalProjectMember(503L, 7L)).isFalse();
        assertThat(repository.isArchivedInternalProjectMember(504L, 7L)).isFalse();
        assertThat(repository.isArchivedInternalProjectMember(505L, 7L)).isFalse();
    }

    @Test
    void rejectsAnArchivedHistoricalRoleWithoutChatViewPermission() {
        jdbc.update("""
            INSERT INTO core_projects (id, code, name, status, asset_status, deleted)
            VALUES (503, 'CTOWER', 'C塔项目', 'INACTIVE', 'ARCHIVED', 1)
            """);
        jdbc.update("""
            UPDATE core_user_project_roles
            SET role_id = 4
            WHERE user_id = 7 AND project_id = 503
            """);

        assertThat(repository.isArchivedInternalProjectMember(503L, 7L)).isFalse();
    }

    @Test
    void rejectsArchivedEntryWithoutAnActiveInternalCollaborationMemberAndRole() {
        jdbc.update("""
            INSERT INTO core_projects (id, code, name, status, asset_status, deleted)
            VALUES (503, 'CTOWER', 'C塔项目', 'INACTIVE', 'ARCHIVED', 1)
            """);
        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'DISABLED'
            WHERE project_id = 503 AND user_id = 7
            """);

        assertThat(repository.findArchivedMessageWorkspace(503L, 7L)).isEmpty();

        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'ACTIVE'
            WHERE project_id = 503 AND user_id = 7
            """);
        jdbc.update("""
            UPDATE collab_roles
            SET status = 'DISABLED'
            WHERE project_id = 503 AND id = 42
            """);

        assertThat(repository.findArchivedMessageWorkspace(503L, 7L)).isEmpty();
    }
}
