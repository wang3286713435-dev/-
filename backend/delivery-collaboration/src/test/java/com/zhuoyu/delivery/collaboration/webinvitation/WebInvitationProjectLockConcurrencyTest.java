package com.zhuoyu.delivery.collaboration.webinvitation;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamWriteGuard;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectUnit;
import com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectUnitRepository;
import com.zhuoyu.delivery.collaboration.project.repository.JdbcProjectSpaceRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

class WebInvitationProjectLockConcurrencyTest {

    private static final Long PROJECT_ID = 504L;
    private static final Long CREATOR_USER_ID = 7005L;
    private static final Long TARGET_USER_ID = 7004L;
    private static final Instant NOW = Instant.parse("2026-07-17T02:00:00Z");

    @Test
    void h2ProjectLockSerializesActivationAndRepositoryStateFaultInjection() throws Exception {
        DataSource dataSource = h2DataSource();
        createH2Schema(dataSource);

        verifyProjectLockAndPostWaitRevalidation(dataSource);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_V48_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:13316/delivery_platform_collab_g1c_.*"
    )
    void realMySqlProjectLockSerializesActivationAndRepositoryStateFaultInjection() throws Exception {
        String url = requiredEnvironment("COLLAB_V48_TEST_URL");
        assertThat(url).startsWith("jdbc:mysql://127.0.0.1:13316/delivery_platform_collab_g1c_");
        DataSource dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("COLLAB_V48_TEST_USERNAME"),
            requiredEnvironment("COLLAB_V48_TEST_PASSWORD")
        );

        verifyProjectLockAndPostWaitRevalidation(dataSource);
    }

    private void verifyProjectLockAndPostWaitRevalidation(DataSource dataSource) throws Exception {
        Fixture activationFirst = createFixture(dataSource);
        try {
            activationFirstPreventsDangerousRoleAndUnitEdits(dataSource, activationFirst);
        } finally {
            cleanupFixture(dataSource, activationFirst);
        }

        Fixture roleEditFirst = createFixture(dataSource);
        try {
            repositoryStateFaultInjectedFirstMakesActivationFailAfterWaitingForProjectLock(
                dataSource,
                roleEditFirst,
                EditKind.ROLE
            );
        } finally {
            cleanupFixture(dataSource, roleEditFirst);
        }

        Fixture unitEditFirst = createFixture(dataSource);
        try {
            repositoryStateFaultInjectedFirstMakesActivationFailAfterWaitingForProjectLock(
                dataSource,
                unitEditFirst,
                EditKind.UNIT
            );
        } finally {
            cleanupFixture(dataSource, unitEditFirst);
        }
    }

    private void activationFirstPreventsDangerousRoleAndUnitEdits(
        DataSource dataSource,
        Fixture fixture
    ) throws Exception {
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var transaction = new TransactionTemplate(transactionManager);
        var projectSpaces = new JdbcProjectSpaceRepository(jdbc);
        var invitations = new JdbcWebInvitationRepository(jdbc);
        var roles = new JdbcProjectRoleRepository(jdbc);
        var units = new JdbcProjectUnitRepository(jdbc);
        var projectLockHeld = new CountDownLatch(1);
        var releaseActivation = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> activation = executor.submit(() -> transaction.execute(status -> {
                projectSpaces.findByProjectIdForUpdate(PROJECT_ID).orElseThrow();
                projectLockHeld.countDown();
                await(releaseActivation);
                invitations.findForUpdate(PROJECT_ID, fixture.tokenHash()).orElseThrow();
                invitations.findAssignableRoleForUpdate(PROJECT_ID, fixture.roleId()).orElseThrow();
                assertThat(invitations.isAssignableUnitForUpdate(PROJECT_ID, fixture.unitId())).isTrue();
                assertThat(invitations.markActivated(
                    PROJECT_ID,
                    fixture.invitationId(),
                    TARGET_USER_ID,
                    NOW
                )).isTrue();
                Long memberId = insertExternalMember(jdbc, fixture.unitId());
                roles.assignIfAbsent(PROJECT_ID, memberId, fixture.roleId(), CREATOR_USER_ID);
                return true;
            }));
            assertThat(projectLockHeld.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            Future<EditDecision> edit = executor.submit(() -> transaction.execute(status -> {
                projectSpaces.findByProjectIdForUpdate(PROJECT_ID).orElseThrow();
                roles.findByProjectAndIdForUpdate(PROJECT_ID, fixture.roleId()).orElseThrow();
                units.findByProjectAndIdForUpdate(PROJECT_ID, fixture.unitId()).orElseThrow();
                var roleUsage = roles.lockUsage(PROJECT_ID, fixture.roleId());
                var unitUsage = units.lockUsage(PROJECT_ID, fixture.unitId());
                return new EditDecision(
                    roleUsage.externalSubjectPresent(),
                    unitUsage.inUse()
                );
            }));

            assertThatThrownBy(() -> edit.get(300, MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseActivation.countDown();

            assertThat(activation.get()).isTrue();
            EditDecision decision = edit.get();
            assertThat(decision.roleDangerousEditRejected()).isTrue();
            assertThat(decision.unitDisableRejected()).isTrue();
            assertThat(invitationStatus(jdbc, fixture.invitationId())).isEqualTo("ACTIVATED");
        } finally {
            releaseActivation.countDown();
            executor.shutdownNow();
        }
    }

    private void repositoryStateFaultInjectedFirstMakesActivationFailAfterWaitingForProjectLock(
        DataSource dataSource,
        Fixture fixture,
        EditKind editKind
    ) throws Exception {
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var transaction = new TransactionTemplate(transactionManager);
        var projectSpaces = new JdbcProjectSpaceRepository(jdbc);
        var roles = new JdbcProjectRoleRepository(jdbc);
        var units = new JdbcProjectUnitRepository(jdbc);
        var editLockHeld = new CountDownLatch(1);
        var releaseEdit = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            // Deliberately bypass ProjectTeamManagementService to inject an invalid lower-layer
            // state. BE-3 separately rejects these changes through the management API; this race
            // proves activation waits for the project lock and revalidates after the other
            // transaction commits.
            Future<Boolean> edit = executor.submit(() -> transaction.execute(status -> {
                projectSpaces.findByProjectIdForUpdate(PROJECT_ID).orElseThrow();
                if (editKind == EditKind.ROLE) {
                    roles.findByProjectAndIdForUpdate(PROJECT_ID, fixture.roleId()).orElseThrow();
                } else {
                    units.findByProjectAndIdForUpdate(PROJECT_ID, fixture.unitId()).orElseThrow();
                }
                editLockHeld.countDown();
                await(releaseEdit);
                if (editKind == EditKind.ROLE) {
                    return roles.updateCustomRole(
                        PROJECT_ID,
                        fixture.roleId(),
                        "高权限角色",
                        null,
                        List.of(new ProjectPermission("TEAM", "MANAGE", DataScope.SELF)),
                        CREATOR_USER_ID
                    );
                }
                return units.disable(PROJECT_ID, fixture.unitId());
            }));
            assertThat(editLockHeld.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            Future<String> activation = executor.submit(() -> {
                try {
                    activationService(dataSource).activate(
                        fixture.activationId(),
                        new WebInvitationDtos.ActivationRequest(
                            "13800138000",
                            "并发测试访客",
                            "StrongPwd!8"
                        )
                    );
                    return "ACTIVATED";
                } catch (BusinessException exception) {
                    return exception.getCode();
                }
            });

            assertThatThrownBy(() -> activation.get(300, MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseEdit.countDown();

            assertThat(edit.get()).isTrue();
            assertThat(activation.get()).isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE");
            assertThat(invitationStatus(jdbc, fixture.invitationId())).isEqualTo("ISSUED");
        } finally {
            releaseEdit.countDown();
            executor.shutdownNow();
        }
    }

    private static WebInvitationApplicationService activationService(DataSource dataSource) {
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        return new WebInvitationApplicationService(
            new JdbcWebInvitationRepository(jdbc),
            mock(WebInvitationAccountGateway.class),
            new CollaborationTokenCodec(),
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            mock(ProjectTeamWriteGuard.class),
            new JdbcProjectSpaceRepository(jdbc),
            transactionManager
        );
    }

    private static Fixture createFixture(DataSource dataSource) {
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
        return transaction.execute(status -> {
            boolean createdSpace = ensureProjectSpace(jdbc);
            var roles = new JdbcProjectRoleRepository(jdbc);
            var units = new JdbcProjectUnitRepository(jdbc);
            var invitations = new JdbcWebInvitationRepository(jdbc);
            var role = roles.createCustomRole(
                PROJECT_ID,
                "BE5_ROLE_" + suffix,
                "BE5并发角色",
                null,
                List.of(new ProjectPermission("BIM", "VIEW", DataScope.SHARED)),
                CREATOR_USER_ID
            );
            var unit = units.create(
                PROJECT_ID,
                "BE5_UNIT_" + suffix,
                "BE5并发单位",
                ProjectUnit.Type.OTHER,
                CREATOR_USER_ID
            );
            String activationId = new CollaborationTokenCodec().randomToken();
            String tokenHash = new CollaborationTokenCodec().sha256(activationId);
            Long invitationId = invitations.insert(new WebInvitationRepository.NewInvitation(
                tokenHash,
                PROJECT_ID,
                "并发测试访客",
                new ProviderSubjectHasher("test-web-invitation-pepper").hash(
                    "PHONE",
                    "COLLAB_WEB_INVITATION",
                    "+8613800138000"
                ),
                "138****8000",
                unit.id(),
                role.id(),
                NOW.plusSeconds(3600),
                CREATOR_USER_ID
            ));
            return new Fixture(
                role.id(),
                unit.id(),
                invitationId,
                activationId,
                tokenHash,
                createdSpace
            );
        });
    }

    private static boolean ensureProjectSpace(NamedParameterJdbcTemplate jdbc) {
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM collab_project_spaces WHERE project_id = :projectId",
            Map.of("projectId", PROJECT_ID),
            Integer.class
        );
        if (count != null && count > 0) {
            return false;
        }
        jdbc.update("""
            INSERT INTO collab_project_spaces (project_id, status, initialized_by)
            VALUES (:projectId, 'ACTIVE', :initializedBy)
            """, new MapSqlParameterSource()
            .addValue("projectId", PROJECT_ID)
            .addValue("initializedBy", CREATOR_USER_ID));
        return true;
    }

    private static Long insertExternalMember(NamedParameterJdbcTemplate jdbc, Long unitId) {
        var keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO collab_project_members (
                project_id, user_id, unit_id, member_type, status, auth_version, invited_by
            ) VALUES (
                :projectId, :userId, :unitId, 'EXTERNAL', 'ACTIVE', 1, :invitedBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", PROJECT_ID)
            .addValue("userId", TARGET_USER_ID)
            .addValue("unitId", unitId)
            .addValue("invitedBy", CREATOR_USER_ID), keyHolder, new String[] {"id"});
        return java.util.Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    private static String invitationStatus(NamedParameterJdbcTemplate jdbc, Long invitationId) {
        return jdbc.queryForObject("""
            SELECT status
            FROM collab_web_invitations
            WHERE project_id = :projectId AND id = :invitationId
            """, Map.of("projectId", PROJECT_ID, "invitationId", invitationId), String.class);
    }

    private static void cleanupFixture(DataSource dataSource, Fixture fixture) {
        var jdbc = new NamedParameterJdbcTemplate(dataSource);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.executeWithoutResult(status -> {
            Map<String, Object> ids = Map.of(
                "projectId", PROJECT_ID,
                "roleId", fixture.roleId(),
                "unitId", fixture.unitId(),
                "invitationId", fixture.invitationId(),
                "targetUserId", TARGET_USER_ID
            );
            jdbc.update("""
                DELETE FROM collab_member_roles
                WHERE project_id = :projectId AND role_id = :roleId
                """, ids);
            jdbc.update("""
                DELETE FROM collab_project_members
                WHERE project_id = :projectId AND user_id = :targetUserId
                  AND member_type = 'EXTERNAL'
                """, ids);
            jdbc.update("""
                DELETE FROM collab_web_invitations
                WHERE project_id = :projectId AND id = :invitationId
                """, ids);
            jdbc.update("""
                DELETE FROM collab_role_permissions
                WHERE project_id = :projectId AND role_id = :roleId
                """, ids);
            jdbc.update("""
                DELETE FROM collab_roles
                WHERE project_id = :projectId AND id = :roleId
                """, ids);
            jdbc.update("""
                DELETE FROM collab_units
                WHERE project_id = :projectId AND id = :unitId
                """, ids);
            if (fixture.createdProjectSpace()) {
                jdbc.update(
                    "DELETE FROM collab_project_spaces WHERE project_id = :projectId",
                    ids
                );
            }
        });
    }

    private static DataSource h2DataSource() {
        return new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            ""
        );
    }

    private static void createH2Schema(DataSource dataSource) {
        var jdbc = new NamedParameterJdbcTemplate(dataSource).getJdbcTemplate();
        jdbc.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                name VARCHAR(255) NOT NULL,
                status VARCHAR(16) NOT NULL,
                asset_status VARCHAR(16),
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("CREATE TABLE core_users (id BIGINT PRIMARY KEY)");
        jdbc.execute("""
            CREATE TABLE collab_project_spaces (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL UNIQUE,
                status VARCHAR(16) NOT NULL,
                initialized_by BIGINT NOT NULL,
                initialized_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_roles (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(128) NOT NULL,
                description VARCHAR(512),
                role_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL,
                created_by BIGINT NOT NULL,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                UNIQUE (project_id, code),
                UNIQUE (project_id, id)
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_role_permissions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                module_code VARCHAR(64) NOT NULL,
                action_code VARCHAR(64) NOT NULL,
                data_scope VARCHAR(32) NOT NULL,
                created_by BIGINT NOT NULL,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                UNIQUE (project_id, role_id, module_code, action_code)
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_units (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(255) NOT NULL,
                unit_type VARCHAR(32) NOT NULL,
                status VARCHAR(16) NOT NULL,
                created_by BIGINT NOT NULL,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                UNIQUE (project_id, code),
                UNIQUE (project_id, id)
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_project_members (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                unit_id BIGINT,
                member_type VARCHAR(16) NOT NULL,
                status VARCHAR(16) NOT NULL,
                auth_version BIGINT NOT NULL,
                invited_by BIGINT,
                joined_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                UNIQUE (project_id, user_id),
                UNIQUE (project_id, id)
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_member_roles (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                assigned_by BIGINT NOT NULL,
                assigned_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                UNIQUE (project_id, member_id, role_id)
            )
            """);
        jdbc.execute("""
            CREATE TABLE collab_web_invitations (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                token_hash CHAR(43) NOT NULL UNIQUE,
                project_id BIGINT NOT NULL,
                invitee_name VARCHAR(128) NOT NULL,
                phone_hash CHAR(64) NOT NULL,
                phone_masked VARCHAR(32) NOT NULL,
                unit_id BIGINT,
                role_id BIGINT NOT NULL,
                target_user_id BIGINT,
                status VARCHAR(16) NOT NULL,
                expires_at TIMESTAMP NOT NULL,
                activated_at TIMESTAMP,
                revoked_at TIMESTAMP,
                created_by BIGINT NOT NULL,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """);
        jdbc.update("""
            INSERT INTO core_projects (id, name, status, asset_status, deleted)
            VALUES (?, ?, 'ACTIVE', 'ACTIVE', 0)
            """, PROJECT_ID, "乙项目");
        jdbc.update("INSERT INTO core_users (id) VALUES (?), (?)", CREATOR_USER_ID, TARGET_USER_ID);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new IllegalStateException("concurrency test latch timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("concurrency test interrupted", exception);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must be set for the real MySQL test");
        }
        return value;
    }

    private enum EditKind {
        ROLE,
        UNIT
    }

    private record EditDecision(
        boolean roleDangerousEditRejected,
        boolean unitDisableRejected
    ) {
    }

    private record Fixture(
        Long roleId,
        Long unitId,
        Long invitationId,
        String activationId,
        String tokenHash,
        boolean createdProjectSpace
    ) {
    }
}
