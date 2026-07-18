package com.zhuoyu.delivery.collaboration.webinvitation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcWebInvitationRepositoryTest {

    private NamedParameterJdbcTemplate jdbc;
    private JdbcWebInvitationRepository repository;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:web-invitation-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbc = new NamedParameterJdbcTemplate(dataSource);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                name VARCHAR(255) NOT NULL,
                status VARCHAR(16) NOT NULL,
                asset_status VARCHAR(16),
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_units (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                name VARCHAR(255) NOT NULL,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_roles (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(128) NOT NULL,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_project_members (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_member_roles (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_role_permissions (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                module_code VARCHAR(64) NOT NULL,
                action_code VARCHAR(64) NOT NULL,
                data_scope VARCHAR(32) NOT NULL
            )
            """);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE collab_web_invitations (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                token_hash CHAR(43) NOT NULL UNIQUE,
                project_id BIGINT NOT NULL,
                invitee_name VARCHAR(128) NOT NULL,
                phone_hash CHAR(64) NOT NULL,
                phone_masked VARCHAR(32) NOT NULL,
                unit_id BIGINT,
                role_id BIGINT NOT NULL,
                target_user_id BIGINT,
                status VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
                expires_at TIMESTAMP NOT NULL,
                activated_at TIMESTAMP,
                revoked_at TIMESTAMP,
                created_by BIGINT NOT NULL,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """);
        repository = new JdbcWebInvitationRepository(jdbc);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO core_projects (id, name, status, asset_status, deleted) VALUES
                (503, 'C塔项目', 'ACTIVE', 'ACTIVE', 0),
                (504, '乙项目', 'ACTIVE', 'ACTIVE', 0)
            """);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_units VALUES
                (71, 503, '设计院', 'ACTIVE'),
                (72, 504, '施工方', 'ACTIVE')
            """);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_roles VALUES
                (80, 503, 'PROJECT_OWNER', '项目负责人', 'ACTIVE'),
                (81, 503, 'EXTERNAL_PARTICIPANT', '受邀外部方', 'ACTIVE'),
                (88, 503, 'CUSTOM_COORDINATOR', '协同管理员', 'ACTIVE'),
                (89, 503, 'EXTERNAL_PROJECT_READER', '项目级外部查看人', 'ACTIVE'),
                (82, 504, 'EXTERNAL_PARTICIPANT', '受邀外部方', 'ACTIVE'),
                (83, 504, 'PROJECT_OWNER', '项目负责人', 'ACTIVE')
            """);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_project_members VALUES
                (61, 503, 7, 'ACTIVE'),
                (62, 504, 8, 'ACTIVE')
            """);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_member_roles (project_id, member_id, role_id) VALUES
                (503, 61, 80),
                (504, 62, 83)
            """);
        jdbc.getJdbcTemplate().update("""
            INSERT INTO collab_role_permissions (project_id, role_id, module_code, action_code, data_scope)
            VALUES
                (503, 81, 'BIM', 'VIEW', 'SHARED'),
                (503, 88, 'TEAM', 'MANAGE', 'SELF'),
                (503, 89, 'BIM', 'VIEW', 'PROJECT')
            """);
    }

    @Test
    void insertWritesOnlyProvidedTokenAndPhoneDigests() {
        Instant expiresAt = Instant.parse("2026-07-14T08:00:00Z");

        Long id = repository.insert(new WebInvitationRepository.NewInvitation(
            "1234567890123456789012345678901234567890123",
            503L,
            "张工",
            "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd",
            "138****8000",
            71L,
            81L,
            expiresAt,
            7L
        ));

        Map<String, Object> row = jdbc.queryForMap("""
            SELECT token_hash, phone_hash, phone_masked, status, project_id, unit_id, role_id
            FROM collab_web_invitations
            WHERE id = :id
            """, Map.of("id", id));
        assertThat(row)
            .containsEntry("TOKEN_HASH", "1234567890123456789012345678901234567890123")
            .containsEntry("PHONE_HASH", "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd")
            .containsEntry("PHONE_MASKED", "138****8000")
            .containsEntry("STATUS", "ISSUED")
            .containsEntry("PROJECT_ID", 503L)
            .containsEntry("UNIT_ID", 71L)
            .containsEntry("ROLE_ID", 81L);
    }

    @Test
    void deletedCoreProjectIsUnavailableForActivationWithoutAffectingAnotherProject() {
        jdbc.update("UPDATE core_projects SET deleted = 1 WHERE id = :projectId", Map.of("projectId", 503L));

        assertThat(repository.isActiveCoreProjectForUpdate(503L)).isFalse();
        assertThat(repository.isActiveCoreProjectForUpdate(504L)).isTrue();
    }

    @Test
    void inactiveCoreProjectIsUnavailableForActivation() {
        jdbc.update(
            "UPDATE core_projects SET status = 'INACTIVE' WHERE id = :projectId",
            Map.of("projectId", 503L)
        );

        assertThat(repository.isActiveCoreProjectForUpdate(503L)).isFalse();
    }

    @Test
    void archivedCoreProjectIsUnavailableForActivation() {
        jdbc.update(
            "UPDATE core_projects SET asset_status = 'ARCHIVED' WHERE id = :projectId",
            Map.of("projectId", 503L)
        );

        assertThat(repository.isActiveCoreProjectForUpdate(503L)).isFalse();
    }

    @Test
    void publicPreviewReadsOnlyNonSensitiveInvitationFields() {
        Instant expiresAt = Instant.parse("2026-07-14T08:00:00Z");
        repository.insert(new WebInvitationRepository.NewInvitation(
            "1234567890123456789012345678901234567890123",
            503L,
            "张工",
            "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd",
            "138****8000",
            71L,
            81L,
            expiresAt,
            7L
        ));

        WebInvitationRepository.InvitationPreview preview = repository
            .findPreviewByTokenHash("1234567890123456789012345678901234567890123")
            .orElseThrow();

        assertThat(preview.projectId()).isEqualTo(503L);
        assertThat(preview.projectName()).isEqualTo("C塔项目");
        assertThat(preview.inviteeName()).isEqualTo("张工");
        assertThat(preview.phoneMasked()).isEqualTo("138****8000");
        assertThat(preview.unitName()).isEqualTo("设计院");
        assertThat(preview.roleName()).isEqualTo("受邀外部方");
        assertThat(preview.expiresAt()).isEqualTo(expiresAt);
        assertThat(preview.getClass().getRecordComponents())
            .extracting(component -> component.getName())
            .doesNotContain("tokenHash", "phoneHash", "targetUserId", "createdBy");
    }

    @Test
    void conditionalActivationHasExactlyOneConcurrentWinner() throws Exception {
        Instant expiresAt = Instant.parse("2026-07-14T08:00:00Z");
        Long invitationId = repository.insert(new WebInvitationRepository.NewInvitation(
            "1234567890123456789012345678901234567890123",
            503L,
            "张工",
            "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd",
            "138****8000",
            71L,
            81L,
            expiresAt,
            7L
        ));
        Instant activatedAt = Instant.parse("2026-07-13T08:00:00Z");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = executor.submit(() -> {
                ready.countDown();
                start.await();
                return repository.markActivated(503L, invitationId, 42L, activatedAt);
            });
            Future<Boolean> second = executor.submit(() -> {
                ready.countDown();
                start.await();
                return repository.markActivated(503L, invitationId, 43L, activatedAt);
            });
            ready.await();
            start.countDown();

            assertThat(java.util.List.of(first.get(), second.get()))
                .containsExactlyInAnyOrder(true, false);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void managementListCannotReturnAnotherProjectsInvitations() {
        repository.insert(new WebInvitationRepository.NewInvitation(
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            503L, "甲邀请", "a".repeat(64), "138****8000", 71L, 81L,
            Instant.parse("2026-07-14T08:00:00Z"), 7L
        ));
        repository.insert(new WebInvitationRepository.NewInvitation(
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            504L, "乙邀请", "b".repeat(64), "139****9000", 72L, 82L,
            Instant.parse("2026-07-14T08:00:00Z"), 8L
        ));

        assertThat(repository.findAllByProject(503L))
            .extracting(WebInvitationRepository.ManagementInvitation::inviteeName)
            .containsExactly("甲邀请");
    }

    @Test
    void assignableAndActivationQueriesDetectCustomTeamManagementPermission() {
        assertThat(repository.findAssignableRoleForUpdate(503L, 81L).orElseThrow().teamManagementAllowed()).isFalse();
        assertThat(repository.findAssignableRoleForUpdate(503L, 88L).orElseThrow().teamManagementAllowed()).isTrue();
        assertThat(repository.findAssignableRoleForUpdate(503L, 81L).orElseThrow().restrictedDataScopePresent()).isFalse();
        assertThat(repository.findAssignableRoleForUpdate(503L, 88L).orElseThrow().restrictedDataScopePresent()).isFalse();
        for (String restrictedScope : java.util.List.of("UNIT", "DISCIPLINE", "PROJECT")) {
            jdbc.update("""
                UPDATE collab_role_permissions
                SET data_scope = :dataScope
                WHERE project_id = 503 AND role_id = 89
                """, Map.of("dataScope", restrictedScope));
            assertThat(repository.findAssignableRoleForUpdate(503L, 89L).orElseThrow().restrictedDataScopePresent())
                .as("scope %s must be rejected for external invitations", restrictedScope)
                .isTrue();
        }
        repository.insert(new WebInvitationRepository.NewInvitation(
            "ccccccccccccccccccccccccccccccccccccccccccc",
            503L, "管理角色邀请", "c".repeat(64), "138****8000", 71L, 88L,
            Instant.parse("2026-07-14T08:00:00Z"), 7L
        ));

        assertThat(repository.findForUpdate(503L, "ccccccccccccccccccccccccccccccccccccccccccc")
            .orElseThrow().roleId()).isEqualTo(88L);
        assertThat(repository.findAssignableRoleForUpdate(503L, 88L)
            .orElseThrow().teamManagementAllowed()).isTrue();

        repository.insert(new WebInvitationRepository.NewInvitation(
            "ddddddddddddddddddddddddddddddddddddddddddd",
            503L, "项目范围邀请", "d".repeat(64), "138****8000", 71L, 89L,
            Instant.parse("2026-07-14T08:00:00Z"), 7L
        ));
        assertThat(repository.findForUpdate(503L, "ddddddddddddddddddddddddddddddddddddddddddd")
            .orElseThrow().roleId()).isEqualTo(89L);
        assertThat(repository.findAssignableRoleForUpdate(503L, 89L)
            .orElseThrow().restrictedDataScopePresent()).isTrue();
    }
}
