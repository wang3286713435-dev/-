package com.zhuoyu.delivery.collaboration.webinvitation;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcWebInvitationAccountGatewayTest {

    private NamedParameterJdbcTemplate jdbc;
    private JdbcWebInvitationAccountGateway gateway;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:web-invitation-account-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbc = new NamedParameterJdbcTemplate(dataSource);
        jdbc.getJdbcTemplate().execute("""
            CREATE ALIAS IF NOT EXISTS HEX
            FOR "com.zhuoyu.delivery.collaboration.testsupport.H2MySqlFunctions.hex"
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE ALIAS IF NOT EXISTS RANDOM_BYTES
            FOR "com.zhuoyu.delivery.collaboration.testsupport.H2MySqlFunctions.randomBytes"
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_users (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                username VARCHAR(64) NOT NULL UNIQUE,
                phone_number VARCHAR(32) UNIQUE,
                password_hash VARCHAR(255) NOT NULL,
                display_name VARCHAR(128) NOT NULL,
                status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
                account_type VARCHAR(32) NOT NULL DEFAULT 'COMPANY',
                created_by BIGINT,
                updated_by BIGINT,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_roles (
                id BIGINT PRIMARY KEY,
                code VARCHAR(64) NOT NULL UNIQUE,
                template_type VARCHAR(32) NOT NULL DEFAULT 'SYSTEM_DEFAULT',
                template_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
                asset_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_user_project_roles (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                created_by BIGINT,
                updated_by BIGINT,
                deleted TINYINT NOT NULL DEFAULT 0,
                UNIQUE (user_id, project_id, role_id)
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_project_members (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                public_id VARCHAR(48) UNIQUE,
                project_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                unit_id BIGINT,
                member_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL,
                auth_version BIGINT NOT NULL,
                messaging_episode BIGINT NOT NULL DEFAULT 1,
                messaging_episode_started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
                messaging_episode_auth_version BIGINT NOT NULL DEFAULT 1,
                invited_by BIGINT,
                disabled_at TIMESTAMP,
                UNIQUE (project_id, user_id)
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_roles (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_member_roles (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                assigned_by BIGINT NOT NULL,
                UNIQUE (project_id, member_id, role_id)
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_role_permissions (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                module_code VARCHAR(64) NOT NULL,
                action_code VARCHAR(64) NOT NULL
            )
            """);
        gateway = new JdbcWebInvitationAccountGateway(
            jdbc,
            new AuthorizationMutationLockService(
                new JdbcAuthorizationMutationLockRepository(jdbc)
            )
        );
        jdbc.getJdbcTemplate().update(
            "INSERT INTO core_projects (id) VALUES (503)"
        );
        jdbc.getJdbcTemplate().update("""
            INSERT INTO core_users (
                id, username, phone_number, password_hash, display_name,
                status, account_type, deleted
            ) VALUES (
                42, 'external-42', '+8613900139000', 'test-only', 'External 42',
                'ACTIVE', 'COLLAB_EXTERNAL', 0
            )
            """);
        jdbc.getJdbcTemplate().update(
            "INSERT INTO core_roles (id, code, deleted) VALUES (1, 'PROJECT_ADMIN', 0), (3, 'PROJECT_VIEWER', 0)"
        );
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_roles (id, project_id, code, status) VALUES
                (80, 503, 'PROJECT_OWNER', 'ACTIVE'),
                (81, 503, 'EXTERNAL_PARTICIPANT', 'ACTIVE'),
                (88, 503, 'CUSTOM_COORDINATOR', 'ACTIVE')
            """);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_role_permissions (project_id, role_id, module_code, action_code)
            VALUES (503, 88, 'TEAM', 'MANAGE')
            """);
    }

    @Test
    void createsOnlyRestrictedExternalAccountWithEncodedPassword() {
        Long userId = gateway.createExternalAccount(new WebInvitationAccountGateway.NewExternalAccount(
            "collab_ext_1234567890123456789012345678901234567890123456789012",
            "+8613800138000",
            "{bcrypt}encoded-password",
            "张工",
            7L
        ));

        Map<String, Object> row = jdbc.queryForMap("""
            SELECT username, phone_number, password_hash, display_name, status, account_type, created_by
            FROM core_users
            WHERE id = :userId
            """, Map.of("userId", userId));
        assertThat(row)
            .containsEntry("USERNAME", "collab_ext_1234567890123456789012345678901234567890123456789012")
            .containsEntry("PHONE_NUMBER", "+8613800138000")
            .containsEntry("PASSWORD_HASH", "{bcrypt}encoded-password")
            .containsEntry("DISPLAY_NAME", "张工")
            .containsEntry("STATUS", "ACTIVE")
            .containsEntry("ACCOUNT_TYPE", "COLLAB_EXTERNAL")
            .containsEntry("CREATED_BY", 7L);
    }

    @Test
    void activationLockReturnsTheCurrentCredentialAndAccountState() {
        jdbc.update("""
            UPDATE core_users
            SET password_hash = :passwordHash
            WHERE id = 42
            """, Map.of("passwordHash", "{bcrypt}current-password"));

        assertThat(gateway.lockByIdAndNormalizedPhoneForActivation(
            42L,
            "+8613900139000"
        )).contains(new WebInvitationAccountGateway.ExistingAccount(
            42L,
            "{bcrypt}current-password",
            "ACTIVE",
            "COLLAB_EXTERNAL"
        ));
    }

    @Test
    void externalProjectQualificationKeepsOnlyProjectViewerActive() {
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, created_by, updated_by, deleted
            ) VALUES (
                :userId, :projectId, 1, 7, 7, 0
            )
            """, Map.of("userId", 42L, "projectId", 503L));

        gateway.ensureProjectViewerAccess(42L, 503L, 7L);

        assertThat(jdbc.queryForList("""
            SELECT r.code
            FROM core_user_project_roles upr
            JOIN core_roles r ON r.id = upr.role_id
            WHERE upr.user_id = :userId
              AND upr.project_id = :projectId
              AND upr.deleted = 0
            ORDER BY r.code
            """, Map.of("userId", 42L, "projectId", 503L), String.class))
            .containsExactly("PROJECT_VIEWER");
    }

    @Test
    void externalMembershipReactivatesAndCannotReceiveOwnerRole() {
        Long memberId = gateway.upsertExternalMember(503L, 42L, 71L, 7L);
        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'DISABLED', auth_version = 4, disabled_at = CURRENT_TIMESTAMP
            WHERE id = :memberId
            """, Map.of("memberId", memberId));

        Long reactivatedId = gateway.upsertExternalMember(503L, 42L, 72L, 7L);
        gateway.replaceMemberRole(503L, reactivatedId, 81L, 7L);

        assertThat(reactivatedId).isEqualTo(memberId);
        assertThat(jdbc.queryForMap("""
            SELECT unit_id, member_type, status, auth_version,
                   messaging_episode, messaging_episode_auth_version,
                   invited_by, disabled_at
            FROM collab_project_members
            WHERE id = :memberId
            """, Map.of("memberId", memberId)))
            .containsEntry("UNIT_ID", 72L)
            .containsEntry("MEMBER_TYPE", "EXTERNAL")
            .containsEntry("STATUS", "ACTIVE")
            .containsEntry("AUTH_VERSION", 5L)
            .containsEntry("MESSAGING_EPISODE", 2L)
            .containsEntry("MESSAGING_EPISODE_AUTH_VERSION", 5L)
            .containsEntry("INVITED_BY", 7L)
            .containsEntry("DISABLED_AT", null);
        assertThat(jdbc.queryForObject("""
            SELECT role_id
            FROM collab_member_roles
            WHERE project_id = :projectId AND member_id = :memberId
            """, Map.of("projectId", 503L, "memberId", memberId), Long.class)).isEqualTo(81L);

        assertThatThrownBy(() -> gateway.replaceMemberRole(503L, memberId, 80L, 7L))
            .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("""
            SELECT role_id
            FROM collab_member_roles
            WHERE project_id = :projectId AND member_id = :memberId
            """, Map.of("projectId", 503L, "memberId", memberId), Long.class)).isEqualTo(81L);
    }

    @Test
    void externalMembershipCannotReceiveCustomRoleWithTeamManagementPermission() {
        Long memberId = gateway.upsertExternalMember(503L, 42L, null, 7L);
        gateway.replaceMemberRole(503L, memberId, 81L, 7L);

        assertThatThrownBy(() -> gateway.replaceMemberRole(503L, memberId, 88L, 7L))
            .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("""
            SELECT role_id
            FROM collab_member_roles
            WHERE project_id = :projectId AND member_id = :memberId
            """, Map.of("projectId", 503L, "memberId", memberId), Long.class)).isEqualTo(81L);
    }
}
