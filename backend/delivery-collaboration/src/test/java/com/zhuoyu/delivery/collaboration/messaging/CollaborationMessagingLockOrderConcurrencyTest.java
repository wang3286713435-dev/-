package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.auth.repository.JdbcUnifiedSessionRevocationRepository;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamReconciliationService;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Conversation;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.ConversationView;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.LockedMember;
import com.zhuoyu.delivery.collaboration.messaging.MessagingRepository.Member;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.application.CoreProjectRoleMapper;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.gateway.JdbcCoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.JdbcProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.ProjectSessionInvalidationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.core.user.application.EmployeeManagementApplicationService;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleItem;
import com.zhuoyu.delivery.core.user.dto.EmployeeProjectRoleUpdateRequest;
import com.zhuoyu.delivery.core.user.dto.EmployeeStatusUpdateRequest;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class CollaborationMessagingLockOrderConcurrencyTest {

    private static final Long PROJECT_ID = 503L;
    private static final Instant NOW = Instant.parse("2026-07-28T10:00:00Z");
    private static final String CONVERSATION_ID =
        "cnv_0123456789abcdef0123456789abcdef";

    @Test
    void centralRevokeAndMessageSendUseCoreUserThenMemberOrderWithoutDeadlock()
        throws Exception {
        LockProbe locks = new LockProbe();
        MessagingRepository repository = lockAwareRepository(locks);
        Member actor = member(21L, 7L, "mbr_0123456789abcdef0123456789abcdef");
        Conversation discussion = discussion();
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actor.id()))
            .thenReturn(Optional.of(actor));
        when(repository.findVisibleConversation(PROJECT_ID, CONVERSATION_ID, actor))
            .thenReturn(Optional.of(discussion));
        when(repository.findIdempotentMessage(
            PROJECT_ID,
            discussion.id(),
            actor,
            "device:revoke-race"
        )).thenReturn(Optional.empty());
        when(repository.countMessagesInWindow(PROJECT_ID, actor, 10)).thenAnswer(invocation -> {
            locks.releaseAll();
            return 1;
        });
        CollaborationMessagingProperties properties = new CollaborationMessagingProperties();
        properties.setMessagesPerTenSeconds(1);
        var writer = new CollaborationMessageWriteService(
            properties,
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            safeAuthorization(),
            safeProjectSpaces(),
            safeCoreMemberships(locks)
        );
        CountDownLatch revokeHasCoreUser = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var revoke = executor.submit(() -> {
                locks.lockUsers(List.of(actor.userId()));
                revokeHasCoreUser.countDown();
                Thread.sleep(100);
                locks.lockMembers(List.of(actor.id()));
                locks.releaseAll();
                return true;
            });
            assertThat(revokeHasCoreUser.await(1, TimeUnit.SECONDS)).isTrue();
            var send = executor.submit(() -> {
                try {
                    writer.execute(new CollaborationMessageWriteService.Command(
                        PROJECT_ID,
                        context(actor),
                        actor,
                        CONVERSATION_ID,
                        "device:revoke-race",
                        "a".repeat(64),
                        "撤权并发验证",
                        List.of()
                    ));
                    return false;
                } catch (MessagingRateLimitException expected) {
                    return true;
                } finally {
                    locks.releaseAll();
                }
            });

            assertThat(revoke.get(2, TimeUnit.SECONDS)).isTrue();
            assertThat(send.get(2, TimeUnit.SECONDS)).isTrue();
        }
        locks.assertEveryThreadUsedCoreUserBeforeMember();
    }

    @Test
    void oppositeDirectConversationRequestsUseTheSameSortedLockSet() throws Exception {
        LockProbe locks = new LockProbe();
        MessagingRepository repository = lockAwareRepository(locks);
        Member actorA = member(21L, 7L, "mbr_0123456789abcdef0123456789abcdef");
        Member actorB = member(22L, 8L, "mbr_ffffffffffffffffffffffffffffffff");
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actorA.id()))
            .thenReturn(Optional.of(actorA));
        when(repository.findLockedActiveInternalMember(PROJECT_ID, actorB.id()))
            .thenReturn(Optional.of(actorB));
        Conversation direct = new Conversation(
            41L,
            CONVERSATION_ID,
            Conversation.Type.DIRECT,
            0,
            actorA.id(),
            actorB.id()
        );
        when(repository.openDirect(eq(PROJECT_ID), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any())).thenReturn(direct);
        when(repository.describeVisibleConversation(
            eq(PROJECT_ID),
            eq(direct),
            org.mockito.ArgumentMatchers.any()
        )).thenAnswer(invocation -> {
            Member actor = invocation.getArgument(2);
            Member counterpart = actor.id().equals(actorA.id()) ? actorB : actorA;
            locks.releaseAll();
            return new ConversationView(direct, counterpart, null, 0, 0, 0);
        });
        var writer = new CollaborationConversationWriteService(
            repository,
            safeAuthorization(),
            safeProjectSpaces(),
            safeCoreMemberships(locks)
        );
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var aToB = executor.submit(() -> {
                start.await();
                try {
                    return writer.openDirect(
                        new CollaborationConversationWriteService.OpenDirectCommand(
                            PROJECT_ID,
                            context(actorA),
                            actorA,
                            actorB
                        )
                    );
                } finally {
                    locks.releaseAll();
                }
            });
            var bToA = executor.submit(() -> {
                start.await();
                try {
                    return writer.openDirect(
                        new CollaborationConversationWriteService.OpenDirectCommand(
                            PROJECT_ID,
                            context(actorB),
                            actorB,
                            actorA
                        )
                    );
                } finally {
                    locks.releaseAll();
                }
            });
            start.countDown();

            assertThat(aToB.get(2, TimeUnit.SECONDS).view().conversation()).isEqualTo(direct);
            assertThat(bToA.get(2, TimeUnit.SECONDS).view().conversation()).isEqualTo(direct);
        }
        locks.assertEveryThreadUsedExactOrder(
            List.of("U:7", "U:8", "M:21", "M:22")
        );
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void realMySqlDirectSendSerializesWithTargetRevokeAndRejectedSendIsZeroWrite()
        throws Exception {
        String url = requiredEnvironment("COLLAB_MSG1_TEST_URL");
        assertThat(url).startsWith(
            "jdbc:mysql://127.0.0.1:33378/delivery_platform_collab_msg1_"
        );
        DataSource dataSource = new DriverManagerDataSource(
            url,
            requiredEnvironment("COLLAB_MSG1_TEST_USERNAME"),
            requiredEnvironment("COLLAB_MSG1_TEST_PASSWORD")
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        normalizeRealAuthorizationState(jdbc);
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcMessagingRepository repository = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        var projectSpaces = new JdbcProjectSpaceRepository(named);
        var coreMemberships = new JdbcCoreProjectMembershipSource(named);
        var sessionRevocations = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var authorization = new ProjectAuthorizationApplicationService(
            new PermissionRepository(named),
            mock(SystemRoleApplicationService.class)
        );
        Member actor = repository.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member target = repository.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Long targetRoleAssignmentId = jdbc.queryForObject("""
            SELECT id
            FROM core_user_project_roles
            WHERE project_id = 1
              AND user_id = 2
              AND role_id = 2
            ORDER BY id
            LIMIT 1
            """, Long.class);
        assertThat(targetRoleAssignmentId).isNotNull();
        jdbc.update(
            "UPDATE core_user_project_roles SET deleted = 0 WHERE id = ?",
            targetRoleAssignmentId
        );
        WorkspaceAccessContext context = new WorkspaceAccessContext(
            1L,
            actor.userId(),
            1L,
            actor.id(),
            ProjectMembership.MemberType.INTERNAL,
            1,
            NOW.plusSeconds(600)
        );
        var transactionManager = new DataSourceTransactionManager(dataSource);
        try {
            writerFirstMakesTargetRevokeWait(
                transactionManager,
                jdbc,
                repository,
                authorization,
                projectSpaces,
                coreMemberships,
                context,
                actor,
                target,
                targetRoleAssignmentId,
                realAuthorizationLocks(named),
                sessionRevocations
            );
            revokeFirstMakesSendWaitThenRejectWithoutLedgerWrites(
                transactionManager,
                jdbc,
                repository,
                authorization,
                projectSpaces,
                coreMemberships,
                sessionRevocations,
                context,
                actor,
                target,
                targetRoleAssignmentId
            );
        } finally {
            jdbc.update(
                "UPDATE core_user_project_roles SET deleted = 0 WHERE id = ?",
                targetRoleAssignmentId
            );
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void realMySqlNonEmptyProjectRoleReplacementAndDirectOpenShareProjectThenUserOrder()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var employees = new EmployeeManagementRepository(named);
        var revocationRepository = spy(new JdbcUnifiedSessionRevocationRepository(named));
        var sessions = new UnifiedSessionRevocationService(
            revocationRepository
        );
        var systemRoles = new SystemRoleApplicationService(
            new SystemRoleRepository(named),
            sessions,
            realAuthorizationLocks(named)
        );
        var service = new EmployeeManagementApplicationService(
            employees,
            mock(AuditLogApplicationService.class),
            mock(PasswordEncoder.class),
            systemRoles,
            sessions,
            realAuthorizationLocks(named)
        );
        JdbcMessagingRepository messaging = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        Member actor = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member target = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        var directWriter = realDirectWriter(named, sessions);
        List<String> roleCodes = prepareExistingAndMissingManualAssignments(jdbc);
        CountDownLatch targetUserHeld = new CountDownLatch(1);
        CountDownLatch continueChange = new CountDownLatch(1);
        doAnswer(invocation -> {
            boolean locked = (boolean) invocation.callRealMethod();
            targetUserHeld.countDown();
            await(continueChange);
            return locked;
        }).when(revocationRepository).lockUserForAuthorizationChange(2L);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var change = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    service.updateProjectRoles(
                        1L,
                        2L,
                        new EmployeeProjectRoleUpdateRequest(List.of(
                            new EmployeeProjectRoleItem(
                                1L,
                                roleCodes,
                                null
                            )
                        ), true)
                    );
                    status.setRollbackOnly();
                    return true;
                }));
            assertThat(targetUserHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> directWriter.openDirect(
                    new CollaborationConversationWriteService.OpenDirectCommand(
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    )
                )));
            assertThatThrownBy(() -> direct.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            continueChange.countDown();
            assertThat(change.get(3, TimeUnit.SECONDS)).isTrue();
            assertThat(direct.get(3, TimeUnit.SECONDS).view().conversation().type())
                .isEqualTo(Conversation.Type.DIRECT);
        } finally {
            continueChange.countDown();
        }

        CountDownLatch directHeld = new CountDownLatch(1);
        CountDownLatch releaseDirect = new CountDownLatch(1);
        var authorization = new ProjectAuthorizationApplicationService(
            new PermissionRepository(named),
            systemRoles
        );
        var projectSpaces = new JdbcProjectSpaceRepository(named);
        var coreMemberships = new JdbcCoreProjectMembershipSource(named);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    MessagingWriteAccessGuard.lockDirectOpenAndRequire(
                        messaging,
                        authorization,
                        projectSpaces,
                        coreMemberships,
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    );
                    directHeld.countDown();
                    await(releaseDirect);
                    return true;
                }));
            assertThat(directHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var change = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    service.updateProjectRoles(
                        1L,
                        2L,
                        new EmployeeProjectRoleUpdateRequest(List.of(
                            new EmployeeProjectRoleItem(1L, roleCodes, null)
                        ), true)
                    );
                    return true;
                }));
            assertThatThrownBy(() -> change.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseDirect.countDown();
            assertThat(direct.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(change.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseDirect.countDown();
        }
        assertThat(jdbc.queryForList("""
            SELECT role.code
            FROM core_user_project_roles assignment
            JOIN core_roles role ON role.id = assignment.role_id
            WHERE assignment.user_id = 2
              AND assignment.project_id = 1
              AND assignment.grant_source = 'MANUAL'
              AND assignment.deleted = 0
            ORDER BY role.code
            """, String.class)).containsExactlyInAnyOrderElementsOf(roleCodes);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void realMySqlTwoAdminRevokeAndDirectOpenShareProjectThenSortedUsers()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var systemRoleRepository = spy(new SystemRoleRepository(named));
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var service = new SystemRoleApplicationService(
            systemRoleRepository,
            sessions,
            realAuthorizationLocks(named)
        );
        JdbcMessagingRepository messaging = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        Member actor = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member target = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        var directWriter = realDirectWriter(named, sessions);
        boolean targetWasSuperAdmin =
            systemRoleRepository.hasActiveRole(2L, SystemRoleRepository.SUPER_ADMIN);
        if (!targetWasSuperAdmin) {
            systemRoleRepository.grantSuperAdmin(2L, 1L);
        }
        assertThat(systemRoleRepository.countActiveRole(SystemRoleRepository.SUPER_ADMIN))
            .isGreaterThanOrEqualTo(2);
        CountDownLatch countReached = new CountDownLatch(1);
        CountDownLatch continueCount = new CountDownLatch(1);
        doAnswer(invocation -> {
            countReached.countDown();
            await(continueCount);
            return invocation.callRealMethod();
        }).when(systemRoleRepository).countActiveRole(SystemRoleRepository.SUPER_ADMIN);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var change = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    service.updateSuperAdmin(1L, 2L, false, true);
                    status.setRollbackOnly();
                    return true;
                }));
            assertThat(countReached.await(2, TimeUnit.SECONDS)).isTrue();
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> directWriter.openDirect(
                    new CollaborationConversationWriteService.OpenDirectCommand(
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    )
                )));
            assertThatThrownBy(() -> direct.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            continueCount.countDown();
            assertThat(change.get(3, TimeUnit.SECONDS)).isTrue();
            assertThat(direct.get(3, TimeUnit.SECONDS).view().conversation().type())
                .isEqualTo(Conversation.Type.DIRECT);
        } finally {
            continueCount.countDown();
            if (!targetWasSuperAdmin) {
                systemRoleRepository.revokeSuperAdminAndSystemProjectGrants(2L, 1L);
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void m1TwoActiveAdminsDirectAndTargetRevokeSerializeInBothDirections()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        resetTargetSuperAdmin(jdbc);
        jdbc.update("""
            DELETE FROM core_user_project_roles
            WHERE user_id = 2
              AND project_id = 1
              AND grant_source = 'MANUAL'
            """);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var roleRepository = spy(new SystemRoleRepository(named));
        var systemRoles = new SystemRoleApplicationService(
            roleRepository,
            sessions,
            realAuthorizationLocks(named)
        );
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            systemRoles.updateSuperAdmin(1L, 2L, true, true)
        );
        assertThat(roleRepository.countActiveRole(SystemRoleRepository.SUPER_ADMIN))
            .isEqualTo(2);
        JdbcMessagingRepository messaging = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        Member actor = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member target = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        var authorization = new ProjectAuthorizationApplicationService(
            new PermissionRepository(named),
            systemRoles
        );
        var spaces = new JdbcProjectSpaceRepository(named);
        var memberships = new JdbcCoreProjectMembershipSource(named);
        CountDownLatch directHeld = new CountDownLatch(1);
        CountDownLatch releaseDirect = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    MessagingWriteAccessGuard.lockDirectOpenAndRequire(
                        messaging,
                        authorization,
                        spaces,
                        memberships,
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    );
                    directHeld.countDown();
                    await(releaseDirect);
                    return true;
                }));
            assertThat(directHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var revoke = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> systemRoles.updateSuperAdmin(1L, 2L, false, true)));
            assertThatThrownBy(() -> revoke.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseDirect.countDown();
            assertThat(direct.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(revoke.get(5, TimeUnit.SECONDS)).doesNotContain("SUPER_ADMIN");
        } finally {
            releaseDirect.countDown();
        }

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            systemRoles.updateSuperAdmin(1L, 2L, true, true)
        );
        CountDownLatch revokeHeld = new CountDownLatch(1);
        CountDownLatch releaseRevoke = new CountDownLatch(1);
        doAnswer(invocation -> {
            revokeHeld.countDown();
            await(releaseRevoke);
            return invocation.callRealMethod();
        }).when(roleRepository).countActiveRole(SystemRoleRepository.SUPER_ADMIN);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var revoke = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> systemRoles.updateSuperAdmin(1L, 2L, false, true)));
            assertThat(revokeHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var direct = executor.submit(() -> {
                try {
                    new TransactionTemplate(transactionManager).execute(status ->
                        realDirectWriter(named, sessions).openDirect(
                            new CollaborationConversationWriteService.OpenDirectCommand(
                                1L,
                                context(1L, actor),
                                actor,
                                target
                            )
                        )
                    );
                    return "SUCCESS";
                } catch (BusinessException exception) {
                    return exception.getCode();
                }
            });
            assertThatThrownBy(() -> direct.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseRevoke.countDown();
            assertThat(revoke.get(5, TimeUnit.SECONDS)).doesNotContain("SUPER_ADMIN");
            assertThat(direct.get(5, TimeUnit.SECONDS))
                .isEqualTo("COLLAB_MEMBER_NOT_FOUND");
        } finally {
            releaseRevoke.countDown();
        }
        assertThat(new SystemRoleRepository(named).countActiveRole(
            SystemRoleRepository.SUPER_ADMIN
        )).isEqualTo(1);
        normalizeRealAuthorizationState(jdbc);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void m3DirectAndSuperAdminGrantSerializeInBothDirectionsAndGrantEveryProject()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        resetTargetSuperAdmin(jdbc);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var roleRepository = spy(new SystemRoleRepository(named));
        var systemRoles = new SystemRoleApplicationService(
            roleRepository,
            sessions,
            realAuthorizationLocks(named)
        );
        JdbcMessagingRepository messaging = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        Member actor = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member target = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        var authorization = new ProjectAuthorizationApplicationService(
            new PermissionRepository(named),
            systemRoles
        );
        var projectSpaces = new JdbcProjectSpaceRepository(named);
        var coreMemberships = new JdbcCoreProjectMembershipSource(named);

        CountDownLatch directHeld = new CountDownLatch(1);
        CountDownLatch releaseDirect = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    MessagingWriteAccessGuard.lockDirectOpenAndRequire(
                        messaging,
                        authorization,
                        projectSpaces,
                        coreMemberships,
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    );
                    directHeld.countDown();
                    await(releaseDirect);
                    return true;
                }));
            assertThat(directHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var grant = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> systemRoles.updateSuperAdmin(1L, 2L, true, true)));
            assertThatThrownBy(() -> grant.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseDirect.countDown();
            assertThat(direct.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(grant.get(5, TimeUnit.SECONDS)).contains("SUPER_ADMIN");
        } finally {
            releaseDirect.countDown();
        }
        assertCompleteTargetSuperAdminGrant(jdbc);

        resetTargetSuperAdmin(jdbc);
        CountDownLatch grantHeld = new CountDownLatch(1);
        CountDownLatch releaseGrant = new CountDownLatch(1);
        doAnswer(invocation -> {
            grantHeld.countDown();
            await(releaseGrant);
            return invocation.callRealMethod();
        }).when(roleRepository).grantSuperAdmin(2L, 1L);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var grant = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> systemRoles.updateSuperAdmin(1L, 2L, true, true)));
            assertThat(grantHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> MessagingWriteAccessGuard.lockDirectOpenAndRequire(
                    messaging,
                    authorization,
                    projectSpaces,
                    coreMemberships,
                    1L,
                    context(1L, actor),
                    actor,
                    target
                )));
            assertThatThrownBy(() -> direct.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseGrant.countDown();
            assertThat(grant.get(5, TimeUnit.SECONDS)).contains("SUPER_ADMIN");
            assertThat(direct.get(5, TimeUnit.SECONDS).target()).isEqualTo(target);
        } finally {
            releaseGrant.countDown();
        }
        assertCompleteTargetSuperAdminGrant(jdbc);
        resetTargetSuperAdmin(jdbc);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void m4WholeProjectReconcileSerializesExistingReplacementAndPostEnumerationNewUser()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        resetThirdUserProjectState(jdbc);
        new JdbcProjectRoleRepository(named).seedDefaults(1L, 1L);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var locks = realAuthorizationLocks(named);
        var systemRoles = new SystemRoleApplicationService(
            new SystemRoleRepository(named),
            sessions,
            locks
        );
        var employees = new EmployeeManagementApplicationService(
            new EmployeeManagementRepository(named),
            mock(AuditLogApplicationService.class),
            mock(PasswordEncoder.class),
            systemRoles,
            sessions,
            locks
        );
        var coreMemberships = spy(new JdbcCoreProjectMembershipSource(named));
        var reconciliation = new ProjectTeamReconciliationService(
            new JdbcProjectSpaceRepository(named),
            coreMemberships,
            new JdbcProjectMembershipRepository(named),
            new JdbcProjectRoleRepository(named),
            new CoreProjectRoleMapper(),
            mock(ProjectAuditService.class),
            mock(ProjectSessionInvalidationService.class)
        );
        List<String> existingRoleCodes = prepareExistingAndMissingManualAssignments(jdbc);
        CountDownLatch enumerationFinished = new CountDownLatch(1);
        CountDownLatch releaseReconcile = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            enumerationFinished.countDown();
            await(releaseReconcile);
            return result;
        }).when(coreMemberships).lockAllProjectMembersInOrder(1L);

        try (var executor = Executors.newFixedThreadPool(3)) {
            var reconcile = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> reconciliation.reconcileProject(1L)));
            assertThat(enumerationFinished.await(2, TimeUnit.SECONDS)).isTrue();
            var replaceExisting = executor.submit(() ->
                new TransactionTemplate(transactionManager).execute(status -> {
                    employees.updateProjectRoles(
                        1L,
                        2L,
                        new EmployeeProjectRoleUpdateRequest(List.of(
                            new EmployeeProjectRoleItem(1L, existingRoleCodes, null)
                        ), true)
                    );
                    return true;
                })
            );
            var grantNewUser = executor.submit(() ->
                new TransactionTemplate(transactionManager).execute(status -> {
                    employees.updateProjectRoles(
                        1L,
                        3L,
                        new EmployeeProjectRoleUpdateRequest(List.of(
                            new EmployeeProjectRoleItem(
                                1L,
                                List.of(existingRoleCodes.getFirst()),
                                null
                            )
                        ), true)
                    );
                    return true;
                })
            );
            assertThatThrownBy(() -> replaceExisting.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            assertThatThrownBy(() -> grantNewUser.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseReconcile.countDown();
            assertThat(reconcile.get(5, TimeUnit.SECONDS)).isNotNull();
            assertThat(replaceExisting.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(grantNewUser.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseReconcile.countDown();
        }
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_project_members
            WHERE project_id = 1 AND user_id = 3
            """, Integer.class)).isZero();
        new TransactionTemplate(transactionManager).executeWithoutResult(
            status -> reconciliation.reconcileProject(1L)
        );
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_project_members
            WHERE project_id = 1 AND user_id = 3 AND status = 'ACTIVE'
            """, Integer.class)).isOne();
        resetThirdUserProjectState(jdbc);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void m6DirectOnAnotherProjectReachesItsLedgerWhileFirstProjectPrefixIsHeld()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        seedSecondRealProject(jdbc);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        JdbcMessagingRepository messaging = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        Member actorP1 = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member targetP1 = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member actorP2 = messaging.findActiveInternalMemberSnapshot(
            2L,
            "mbr_2123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member targetP2 = messaging.findActiveInternalMemberSnapshot(
            2L,
            "mbr_3123456789abcdef0123456789abcdef"
        ).orElseThrow();
        var systemRoles = new SystemRoleApplicationService(
            new SystemRoleRepository(named),
            sessions,
            realAuthorizationLocks(named)
        );
        var authorization = new ProjectAuthorizationApplicationService(
            new PermissionRepository(named),
            systemRoles
        );
        var spaces = new JdbcProjectSpaceRepository(named);
        var memberships = new JdbcCoreProjectMembershipSource(named);
        var p2Writer = realDirectWriter(named, sessions);
        CountDownLatch p1PrefixHeld = new CountDownLatch(1);
        CountDownLatch releaseP1 = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var p1 = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    MessagingWriteAccessGuard.lockDirectOpenAndRequire(
                        messaging,
                        authorization,
                        spaces,
                        memberships,
                        1L,
                        context(1L, actorP1),
                        actorP1,
                        targetP1
                    );
                    p1PrefixHeld.countDown();
                    await(releaseP1);
                    return true;
                }));
            assertThat(p1PrefixHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var p2 = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> p2Writer.openDirect(
                    new CollaborationConversationWriteService.OpenDirectCommand(
                        2L,
                        context(2L, actorP2),
                        actorP2,
                        targetP2
                    )
                )));
            assertThat(p2.get(2, TimeUnit.SECONDS).view().conversation().type())
                .isEqualTo(Conversation.Type.DIRECT);
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM collab_conversations
                WHERE project_id = 2 AND conversation_type = 'DIRECT'
                """, Integer.class)).isOne();
            assertThat(p1.isDone()).isFalse();
            releaseP1.countDown();
            assertThat(p1.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseP1.countDown();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void activeSuperAdminDeleteSerializesWithDirectAndProjectRoleWriter()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var locks = realAuthorizationLocks(named);
        var roleRepository = new SystemRoleRepository(named);
        var systemRoles = new SystemRoleApplicationService(
            roleRepository,
            sessions,
            locks
        );
        if (!roleRepository.hasActiveRole(2L, SystemRoleRepository.SUPER_ADMIN)) {
            new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                systemRoles.updateSuperAdmin(1L, 2L, true, true)
            );
        }
        var employeeRepository = spy(new EmployeeManagementRepository(named));
        var employees = new EmployeeManagementApplicationService(
            employeeRepository,
            mock(AuditLogApplicationService.class),
            mock(PasswordEncoder.class),
            systemRoles,
            sessions,
            locks
        );
        JdbcMessagingRepository messaging = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        Member actor = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member target = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        var directWriter = realDirectWriter(named, sessions);
        List<String> roleCodes = prepareExistingAndMissingManualAssignments(jdbc);
        CountDownLatch deleteHeld = new CountDownLatch(1);
        CountDownLatch releaseDelete = new CountDownLatch(1);
        doAnswer(invocation -> {
            deleteHeld.countDown();
            await(releaseDelete);
            return invocation.callRealMethod();
        }).when(employeeRepository).softDeleteUser(2L, 1L);

        try (var executor = Executors.newFixedThreadPool(3)) {
            var deletion = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    employees.deleteEmployee(1L, 2L);
                    status.setRollbackOnly();
                    return true;
                }));
            assertThat(deleteHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> directWriter.openDirect(
                    new CollaborationConversationWriteService.OpenDirectCommand(
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    )
                )));
            var roleWriter = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    employees.updateProjectRoles(
                        1L,
                        2L,
                        new EmployeeProjectRoleUpdateRequest(List.of(
                            new EmployeeProjectRoleItem(1L, roleCodes, null)
                        ), true)
                    );
                    return true;
                }));
            assertThatThrownBy(() -> direct.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            assertThatThrownBy(() -> roleWriter.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseDelete.countDown();
            assertThat(deletion.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(direct.get(5, TimeUnit.SECONDS).view().conversation().type())
                .isEqualTo(Conversation.Type.DIRECT);
            assertThat(roleWriter.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseDelete.countDown();
        }
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_users
            WHERE id = 2 AND status = 'ACTIVE' AND deleted = 0
            """, Integer.class)).isOne();
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void m7TwoLastAdminMutationsSerializeAndExactlyOneIsRejected() throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var locks = realAuthorizationLocks(named);
        var roleRepository = new SystemRoleRepository(named);
        var systemRoles = new SystemRoleApplicationService(
            roleRepository,
            sessions,
            locks
        );
        var employees = new EmployeeManagementApplicationService(
            new EmployeeManagementRepository(named),
            mock(AuditLogApplicationService.class),
            mock(PasswordEncoder.class),
            systemRoles,
            sessions,
            locks
        );
        jdbc.update("UPDATE core_users SET status = 'ACTIVE', deleted = 0, delete_token = 0 WHERE id IN (1, 2)");
        if (!roleRepository.hasActiveRole(2L, SystemRoleRepository.SUPER_ADMIN)) {
            readCommitted(transactionManager).executeWithoutResult(ignored ->
                systemRoles.updateSuperAdmin(1L, 2L, true, true)
            );
        }
        jdbc.update("""
            UPDATE core_user_system_roles
            SET deleted = 1
            WHERE user_id NOT IN (1, 2)
            """);
        assertThat(roleRepository.countActiveRole(SystemRoleRepository.SUPER_ADMIN))
            .isEqualTo(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var disableA = executor.submit(() -> {
                start.await();
                try {
                    readCommitted(transactionManager).executeWithoutResult(ignored ->
                        employees.updateStatus(
                            2L,
                            1L,
                            new EmployeeStatusUpdateRequest("DISABLED")
                        )
                    );
                    return "SUCCESS";
                } catch (BusinessException exception) {
                    return exception.getCode();
                }
            });
            var revokeB = executor.submit(() -> {
                start.await();
                try {
                    readCommitted(transactionManager).executeWithoutResult(ignored ->
                        systemRoles.updateSuperAdmin(1L, 2L, false, true)
                    );
                    return "SUCCESS";
                } catch (BusinessException exception) {
                    return exception.getCode();
                }
            });
            start.countDown();
            List<String> results = List.of(
                disableA.get(5, TimeUnit.SECONDS),
                revokeB.get(5, TimeUnit.SECONDS)
            );
            assertThat(results).containsExactlyInAnyOrder(
                "SUCCESS",
                "CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN"
            );
            assertThat(roleRepository.countActiveRole(SystemRoleRepository.SUPER_ADMIN))
                .isEqualTo(1);
        }

        restoreTwoActiveAdmins(jdbc);
        CountDownLatch swappedStart = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var disableB = executor.submit(() -> {
                swappedStart.await();
                try {
                    readCommitted(transactionManager).executeWithoutResult(ignored ->
                        employees.updateStatus(
                            1L,
                            2L,
                            new EmployeeStatusUpdateRequest("DISABLED")
                        )
                    );
                    return "SUCCESS";
                } catch (BusinessException exception) {
                    return exception.getCode();
                }
            });
            var revokeA = executor.submit(() -> {
                swappedStart.await();
                try {
                    readCommitted(transactionManager).executeWithoutResult(ignored ->
                        systemRoles.updateSuperAdmin(1L, 1L, false, true)
                    );
                    return "SUCCESS";
                } catch (BusinessException exception) {
                    return exception.getCode();
                }
            });
            swappedStart.countDown();
            assertThat(List.of(
                disableB.get(5, TimeUnit.SECONDS),
                revokeA.get(5, TimeUnit.SECONDS)
            )).containsExactlyInAnyOrder(
                "SUCCESS",
                "CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN"
            );
            assertThat(roleRepository.countActiveRole(SystemRoleRepository.SUPER_ADMIN))
                .isEqualTo(1);
        } finally {
            restoreTwoActiveAdmins(jdbc);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void m8ProjectUpsertPathAndDirectSerializeInBothDirectionsWithoutPartialGrant()
        throws Exception {
        DataSource dataSource = realMySqlDataSource();
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        JdbcTemplate jdbc = named.getJdbcTemplate();
        normalizeRealAuthorizationState(jdbc);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        var sessions = new UnifiedSessionRevocationService(
            new JdbcUnifiedSessionRevocationRepository(named)
        );
        var repository = new SystemRoleRepository(named);
        var systemRoles = new SystemRoleApplicationService(
            repository,
            sessions,
            realAuthorizationLocks(named)
        );
        if (!repository.hasActiveRole(2L, SystemRoleRepository.SUPER_ADMIN)) {
            new TransactionTemplate(transactionManager).executeWithoutResult(ignored ->
                systemRoles.updateSuperAdmin(1L, 2L, true, true)
            );
        }
        jdbc.update("""
            DELETE FROM core_user_project_roles
            WHERE user_id = 2
              AND project_id = 1
              AND grant_source = 'SYSTEM_SUPER_ADMIN'
            """);
        JdbcMessagingRepository messaging = new JdbcMessagingRepository(
            named,
            mock(MessagingPublicIdGenerator.class)
        );
        Member actor = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_0123456789abcdef0123456789abcdef"
        ).orElseThrow();
        Member target = messaging.findActiveInternalMemberSnapshot(
            1L,
            "mbr_1123456789abcdef0123456789abcdef"
        ).orElseThrow();
        var directWriter = realDirectWriter(named, sessions);

        CountDownLatch projectHeld = new CountDownLatch(1);
        CountDownLatch releaseProject = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var projectPath = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    systemRoles.lockSuperAdminProjectMutation();
                    systemRoles.lockAllExistingProjectsBeforeSuperAdminUsers();
                    jdbc.update("UPDATE core_projects SET name = name WHERE id = 1");
                    projectHeld.countDown();
                    await(releaseProject);
                    var frozen = systemRoles.freezeActiveSuperAdminsAfterProjectLocked();
                    systemRoles.materializeFrozenProjectGrant(frozen, 1L, 1L);
                    return true;
                }));
            assertThat(projectHeld.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM core_user_project_roles
                WHERE user_id = 2
                  AND project_id = 1
                  AND grant_source = 'SYSTEM_SUPER_ADMIN'
                """, Integer.class)).isZero();
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> directWriter.openDirect(
                    new CollaborationConversationWriteService.OpenDirectCommand(
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    )
                )));
            assertThatThrownBy(() -> direct.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseProject.countDown();
            assertThat(projectPath.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(direct.get(5, TimeUnit.SECONDS).view().conversation().type())
                .isEqualTo(Conversation.Type.DIRECT);
        } finally {
            releaseProject.countDown();
        }
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_project_roles
            WHERE user_id = 2
              AND project_id = 1
              AND grant_source = 'SYSTEM_SUPER_ADMIN'
              AND deleted = 0
            """, Integer.class)).isOne();

        CountDownLatch directHeld = new CountDownLatch(1);
        CountDownLatch releaseDirect = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var direct = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    MessagingWriteAccessGuard.lockDirectOpenAndRequire(
                        messaging,
                        new ProjectAuthorizationApplicationService(
                            new PermissionRepository(named),
                            systemRoles
                        ),
                        new JdbcProjectSpaceRepository(named),
                        new JdbcCoreProjectMembershipSource(named),
                        1L,
                        context(1L, actor),
                        actor,
                        target
                    );
                    directHeld.countDown();
                    await(releaseDirect);
                    return true;
                }));
            assertThat(directHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var projectPath = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    systemRoles.lockSuperAdminProjectMutation();
                    systemRoles.lockAllExistingProjectsBeforeSuperAdminUsers();
                    jdbc.update("UPDATE core_projects SET name = name WHERE id = 1");
                    var frozen = systemRoles.freezeActiveSuperAdminsAfterProjectLocked();
                    systemRoles.materializeFrozenProjectGrant(frozen, 1L, 1L);
                    return true;
                }));
            assertThatThrownBy(() -> projectPath.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseDirect.countDown();
            assertThat(direct.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(projectPath.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseDirect.countDown();
        }
    }

    private static void writerFirstMakesTargetRevokeWait(
        DataSourceTransactionManager transactionManager,
        JdbcTemplate jdbc,
        JdbcMessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        JdbcProjectSpaceRepository projectSpaces,
        JdbcCoreProjectMembershipSource coreMemberships,
        WorkspaceAccessContext context,
        Member actor,
        Member target,
        Long targetRoleAssignmentId,
        AuthorizationMutationLockService authorizationLocks,
        UnifiedSessionRevocationService sessionRevocations
    ) throws Exception {
        CountDownLatch writerHoldsPrefix = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var writer = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    var current = MessagingWriteAccessGuard.lockDirectSendAndRequire(
                        repository,
                        authorization,
                        projectSpaces,
                        coreMemberships,
                        1L,
                        context,
                        actor,
                        target
                    );
                    writerHoldsPrefix.countDown();
                    await(releaseWriter);
                    return current;
                }));
            boolean prefixLocked = writerHoldsPrefix.await(2, TimeUnit.SECONDS);
            if (!prefixLocked && writer.isDone()) {
                writer.get(100, TimeUnit.MILLISECONDS);
            }
            assertThat(prefixLocked).isTrue();
            var revoke = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    authorizationLocks.lockProjectRoleChange(
                        target.userId(),
                        List.of(),
                        List.of()
                    );
                    int updated = jdbc.update(
                        "UPDATE core_user_project_roles SET deleted = 1 WHERE id = ?",
                        targetRoleAssignmentId
                    );
                    sessionRevocations.revokeAllTerminals(
                        target.userId(),
                        context.userId(),
                        "PROJECT_ROLE_CHANGED"
                    );
                    status.setRollbackOnly();
                    return updated;
                }));

            assertThatThrownBy(() -> revoke.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseWriter.countDown();
            assertThat(writer.get(2, TimeUnit.SECONDS).target()).isEqualTo(target);
            assertThat(revoke.get(2, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            releaseWriter.countDown();
        }
    }

    private static void revokeFirstMakesSendWaitThenRejectWithoutLedgerWrites(
        DataSourceTransactionManager transactionManager,
        JdbcTemplate jdbc,
        JdbcMessagingRepository repository,
        ProjectAuthorizationApplicationService authorization,
        JdbcProjectSpaceRepository projectSpaces,
        JdbcCoreProjectMembershipSource coreMemberships,
        UnifiedSessionRevocationService sessionRevocations,
        WorkspaceAccessContext context,
        Member actor,
        Member target,
        Long targetRoleAssignmentId
    ) throws Exception {
        LedgerSnapshot before = ledgerSnapshot(jdbc);
        ProjectAuditService audit = mock(ProjectAuditService.class);
        var writerService = new CollaborationMessageWriteService(
            new CollaborationMessagingProperties(),
            repository,
            mock(MessagingPublicIdGenerator.class),
            Clock.fixed(NOW, ZoneOffset.UTC),
            audit,
            authorization,
            projectSpaces,
            coreMemberships
        );
        CountDownLatch revokeHoldsAssignment = new CountDownLatch(1);
        CountDownLatch releaseRevoke = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var revoke = executor.submit(() -> new TransactionTemplate(transactionManager)
                .execute(status -> {
                    sessionRevocations.lockAuthorizationChange(target.userId());
                    int updated = jdbc.update(
                        "UPDATE core_user_project_roles SET deleted = 1 WHERE id = ?",
                        targetRoleAssignmentId
                    );
                    revokeHoldsAssignment.countDown();
                    await(releaseRevoke);
                    sessionRevocations.revokeAllTerminals(
                        target.userId(),
                        context.userId(),
                        "PROJECT_ROLE_CHANGED"
                    );
                    return updated;
                }));
            assertThat(revokeHoldsAssignment.await(2, TimeUnit.SECONDS)).isTrue();
            var send = executor.submit(() -> {
                try {
                    new TransactionTemplate(transactionManager).execute(status ->
                        writerService.execute(new CollaborationMessageWriteService.Command(
                            1L,
                            context,
                            actor,
                            CONVERSATION_ID,
                            "device:mysql-target-revoked",
                            "a".repeat(64),
                            "撤权后不得写入",
                            List.of(),
                            new CollaborationMessageWriteService.DirectParticipantSnapshot(
                                target,
                                Math.min(actor.id(), target.id()),
                                Math.max(actor.id(), target.id())
                            )
                        ))
                    );
                    return null;
                } catch (BusinessException exception) {
                    return exception;
                }
            });

            assertThatThrownBy(() -> send.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releaseRevoke.countDown();
            assertThat(revoke.get(2, TimeUnit.SECONDS)).isEqualTo(1);
            BusinessException rejected = send.get(2, TimeUnit.SECONDS);
            assertThat(rejected).isNotNull();
            assertThat(rejected.getCode()).isEqualTo("COLLAB_CONVERSATION_NOT_FOUND");
            assertThat(rejected.getStatus().value()).isEqualTo(404);
        } finally {
            releaseRevoke.countDown();
        }

        assertThat(ledgerSnapshot(jdbc)).isEqualTo(before);
        verifyNoInteractions(audit);
    }

    private static LedgerSnapshot ledgerSnapshot(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT
                (SELECT COUNT(*) FROM collab_conversations) AS conversations,
                (SELECT COUNT(*) FROM collab_conversation_participants) AS participants,
                (SELECT COUNT(*) FROM collab_messages) AS messages,
                (SELECT COUNT(*) FROM collab_message_mentions) AS mentions,
                (SELECT COUNT(*) FROM collab_conversation_read_positions) AS read_positions,
                (SELECT COALESCE(SUM(last_sequence), 0) FROM collab_conversations)
                    AS sequence_total
            """, (resultSet, rowNum) -> new LedgerSnapshot(
            resultSet.getLong("conversations"),
            resultSet.getLong("participants"),
            resultSet.getLong("messages"),
            resultSet.getLong("mentions"),
            resultSet.getLong("read_positions"),
            resultSet.getLong("sequence_total")
        ));
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must be set for the real MSG-1 test");
        }
        return value;
    }

    private static DataSource realMySqlDataSource() {
        String url = requiredEnvironment("COLLAB_MSG1_TEST_URL");
        assertThat(url).startsWith(
            "jdbc:mysql://127.0.0.1:33378/delivery_platform_collab_msg1_"
        );
        return new DriverManagerDataSource(
            url,
            requiredEnvironment("COLLAB_MSG1_TEST_USERNAME"),
            requiredEnvironment("COLLAB_MSG1_TEST_PASSWORD")
        );
    }

    private static TransactionTemplate readCommitted(
        DataSourceTransactionManager transactionManager
    ) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    private static Long activeTargetProjectRoleAssignment(JdbcTemplate jdbc) {
        Long assignmentId = jdbc.queryForObject("""
            SELECT id
            FROM core_user_project_roles
            WHERE project_id = 1
              AND user_id = 2
              AND role_id = 2
            ORDER BY id
            LIMIT 1
            """, Long.class);
        assertThat(assignmentId).isNotNull();
        return assignmentId;
    }

    private static CollaborationConversationWriteService realDirectWriter(
        NamedParameterJdbcTemplate jdbc,
        UnifiedSessionRevocationService sessions
    ) {
        MessagingPublicIdGenerator publicIds = mock(MessagingPublicIdGenerator.class);
        when(publicIds.conversationId()).thenAnswer(ignored ->
            "cnv_" + UUID.randomUUID().toString().replace("-", "")
        );
        var systemRoles = new SystemRoleApplicationService(
            new SystemRoleRepository(jdbc),
            sessions,
            realAuthorizationLocks(jdbc)
        );
        return new CollaborationConversationWriteService(
            new JdbcMessagingRepository(jdbc, publicIds),
            new ProjectAuthorizationApplicationService(
                new PermissionRepository(jdbc),
                systemRoles
            ),
            new JdbcProjectSpaceRepository(jdbc),
            new JdbcCoreProjectMembershipSource(jdbc)
        );
    }

    private static AuthorizationMutationLockService realAuthorizationLocks(
        NamedParameterJdbcTemplate jdbc
    ) {
        return new AuthorizationMutationLockService(
            new JdbcAuthorizationMutationLockRepository(jdbc)
        );
    }

    private static List<String> prepareExistingAndMissingManualAssignments(
        JdbcTemplate jdbc
    ) {
        Long existingRoleId = jdbc.queryForObject("""
            SELECT id
            FROM core_roles
            WHERE deleted = 0
              AND template_status = 'ACTIVE'
              AND template_type IN ('SYSTEM_DEFAULT', 'CUSTOM')
            ORDER BY id
            LIMIT 1
            """, Long.class);
        assertThat(existingRoleId).isNotNull();
        Long missingRoleId = jdbc.queryForObject("""
            SELECT id
            FROM core_roles
            WHERE id <> ?
              AND deleted = 0
              AND template_status = 'ACTIVE'
              AND template_type IN ('SYSTEM_DEFAULT', 'CUSTOM')
            ORDER BY id
            LIMIT 1
            """, Long.class, existingRoleId);
        assertThat(missingRoleId).isNotNull();
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source,
                created_by, updated_by, deleted
            ) VALUES (2, 1, ?, 'MANUAL', 1, 1, 0)
            ON DUPLICATE KEY UPDATE deleted = 0, updated_by = 1
            """, existingRoleId);
        jdbc.update("""
            DELETE FROM core_user_project_roles
            WHERE user_id = 2
              AND project_id = 1
              AND role_id = ?
              AND grant_source = 'MANUAL'
            """, missingRoleId);
        return jdbc.queryForList("""
            SELECT code
            FROM core_roles
            WHERE id IN (?, ?)
            ORDER BY id
            """, String.class, existingRoleId, missingRoleId);
    }

    private static void awaitInnoDbLockWait(JdbcTemplate jdbc) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            Integer waits = jdbc.queryForObject(
                "SELECT COUNT(*) FROM performance_schema.data_lock_waits",
                Integer.class
            );
            if (waits != null && waits > 0) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while observing InnoDB lock wait",
                    exception);
            }
        }
        throw new AssertionError("expected an InnoDB lock wait before releasing the mutation");
    }

    private static void normalizeRealAuthorizationState(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO core_user_system_roles (
                user_id, system_role_id, assignment_source,
                created_by, updated_by, deleted
            ) VALUES (1, 1, 'BOOTSTRAP', 1, 1, 0)
            ON DUPLICATE KEY UPDATE
                deleted = 0,
                updated_by = 1
            """);
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source,
                created_by, updated_by, deleted
            )
            SELECT 1, project.id, 1, 'SYSTEM_SUPER_ADMIN', 1, 1, 0
            FROM core_projects project
            WHERE project.status = 'ACTIVE'
              AND project.deleted = 0
              AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
            ON DUPLICATE KEY UPDATE
                deleted = 0,
                updated_by = 1
            """);
        jdbc.update("""
            DELETE FROM core_user_project_roles
            WHERE user_id = 2
              AND grant_source = 'SYSTEM_SUPER_ADMIN'
            """);
        jdbc.update("""
            DELETE FROM core_user_project_roles
            WHERE user_id = 2
              AND project_id = 1
              AND grant_source = 'MANUAL'
              AND role_id <> 2
            """);
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source,
                created_by, updated_by, deleted
            ) VALUES (2, 1, 2, 'MANUAL', 1, 1, 0)
            ON DUPLICATE KEY UPDATE
                deleted = 0,
                updated_by = 1
            """);
        jdbc.update("""
            UPDATE core_users
            SET status = 'ACTIVE',
                deleted = 0,
                delete_token = 0,
                auth_version = 1
            WHERE id IN (1, 2)
            """);
        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'ACTIVE',
                auth_version = 1,
                messaging_episode = 1,
                messaging_episode_auth_version = 1,
                disabled_at = NULL
            WHERE project_id = 1
              AND user_id IN (1, 2)
            """);
        jdbc.update("""
            UPDATE collab_conversation_participants
            SET member_episode = 1,
                status = 'ACTIVE',
                left_at = NULL
            WHERE project_id = 1
              AND conversation_id = 1
            """);
    }

    private static void resetTargetSuperAdmin(JdbcTemplate jdbc) {
        jdbc.update("""
            UPDATE core_user_system_roles assignment
            JOIN core_system_roles role ON role.id = assignment.system_role_id
            SET assignment.deleted = 1,
                assignment.updated_by = 1
            WHERE assignment.user_id = 2
              AND role.code = 'SUPER_ADMIN'
            """);
        jdbc.update("""
            UPDATE core_user_project_roles
            SET deleted = 1,
                updated_by = 1
            WHERE user_id = 2
              AND grant_source = 'SYSTEM_SUPER_ADMIN'
            """);
    }

    private static void restoreTwoActiveAdmins(JdbcTemplate jdbc) {
        normalizeRealAuthorizationState(jdbc);
        jdbc.update("""
            INSERT INTO core_user_system_roles (
                user_id, system_role_id, assignment_source,
                created_by, updated_by, deleted
            ) VALUES (1, 1, 'BOOTSTRAP', 1, 1, 0)
            ON DUPLICATE KEY UPDATE deleted = 0, updated_by = 1
            """);
        jdbc.update("""
            INSERT INTO core_user_system_roles (
                user_id, system_role_id, assignment_source,
                created_by, updated_by, deleted
            ) VALUES (2, 1, 'MANUAL', 1, 1, 0)
            ON DUPLICATE KEY UPDATE deleted = 0, updated_by = 1
            """);
    }

    private static void assertCompleteTargetSuperAdminGrant(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_system_roles assignment
            JOIN core_system_roles role ON role.id = assignment.system_role_id
            WHERE assignment.user_id = 2
              AND assignment.deleted = 0
              AND role.code = 'SUPER_ADMIN'
              AND role.deleted = 0
            """, Integer.class)).isOne();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_project_roles assignment
            JOIN core_projects project ON project.id = assignment.project_id
            JOIN core_roles role ON role.id = assignment.role_id
            WHERE assignment.user_id = 2
              AND assignment.grant_source = 'SYSTEM_SUPER_ADMIN'
              AND assignment.deleted = 0
              AND project.status = 'ACTIVE'
              AND project.deleted = 0
              AND COALESCE(project.asset_status, 'ACTIVE') <> 'ARCHIVED'
              AND role.code = 'PROJECT_ADMIN'
              AND role.deleted = 0
            """, Integer.class)).isEqualTo(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_projects
            WHERE status = 'ACTIVE'
              AND deleted = 0
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            """, Integer.class));
    }

    private static void resetThirdUserProjectState(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO core_users (
                id, username, phone_number, password_hash, display_name,
                status, account_type, auth_version, created_by, updated_by,
                deleted, delete_token
            ) VALUES (
                3, 'msg1-user-3', '18800000003', '{noop}test-only', 'MSG1 用户三',
                'ACTIVE', 'COMPANY', 1, 1, 1, 0, 0
            )
            ON DUPLICATE KEY UPDATE
                status = 'ACTIVE',
                account_type = 'COMPANY',
                deleted = 0,
                delete_token = 0,
                auth_version = 1
            """);
        jdbc.update("""
            DELETE FROM collab_member_roles
            WHERE project_id = 1
              AND member_id IN (
                  SELECT id
                  FROM collab_project_members
                  WHERE project_id = 1 AND user_id = 3
              )
            """);
        jdbc.update("""
            DELETE FROM collab_project_members
            WHERE project_id = 1 AND user_id = 3
            """);
        jdbc.update("""
            DELETE FROM core_user_project_roles
            WHERE project_id = 1 AND user_id = 3
            """);
        jdbc.update("""
            UPDATE core_users
            SET status = 'ACTIVE',
                deleted = 0,
                delete_token = 0,
                auth_version = 1
            WHERE id = 3
            """);
    }

    private static void seedSecondRealProject(JdbcTemplate jdbc) {
        jdbc.update("""
            DELETE FROM collab_conversation_participants
            WHERE project_id = 2
            """);
        jdbc.update("""
            DELETE FROM collab_conversations
            WHERE project_id = 2
            """);
        jdbc.update("""
            INSERT INTO core_projects (
                id, code, name, industry_type, project_stage,
                asset_status, asset_source, status,
                created_by, updated_by, deleted
            ) VALUES (
                2, 'MSG1-P2', 'MSG1 并发项目二', 'OTHER', 'UNKNOWN',
                'ACTIVE', 'TEST', 'ACTIVE',
                1, 1, 0
            )
            ON DUPLICATE KEY UPDATE
                name = VALUES(name),
                asset_status = 'ACTIVE',
                status = 'ACTIVE',
                deleted = 0,
                updated_by = 1
            """);
        jdbc.update("""
            INSERT INTO collab_project_spaces (
                project_id, status, initialized_by
            ) VALUES (2, 'ACTIVE', 1)
            ON DUPLICATE KEY UPDATE
                status = 'ACTIVE',
                initialized_by = 1
            """);
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source,
                created_by, updated_by, deleted
            ) VALUES
                (1, 2, 1, 'MANUAL', 1, 1, 0),
                (2, 2, 2, 'MANUAL', 1, 1, 0)
            ON DUPLICATE KEY UPDATE
                deleted = 0,
                updated_by = 1
            """);
        jdbc.update("""
            INSERT INTO collab_project_members (
                public_id, project_id, user_id, member_type,
                status, auth_version, messaging_episode,
                messaging_episode_auth_version, invited_by
            ) VALUES
                (
                    'mbr_2123456789abcdef0123456789abcdef',
                    2, 1, 'INTERNAL', 'ACTIVE', 1, 1, 1, 1
                ),
                (
                    'mbr_3123456789abcdef0123456789abcdef',
                    2, 2, 'INTERNAL', 'ACTIVE', 1, 1, 1, 1
                )
            ON DUPLICATE KEY UPDATE
                public_id = VALUES(public_id),
                status = 'ACTIVE',
                auth_version = 1,
                messaging_episode = 1,
                messaging_episode_auth_version = 1,
                disabled_at = NULL
            """);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting for concurrent test latch");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("concurrent test interrupted", exception);
        }
    }

    private record LedgerSnapshot(
        long conversations,
        long participants,
        long messages,
        long mentions,
        long readPositions,
        long sequenceTotal
    ) {
    }

    private static MessagingRepository lockAwareRepository(LockProbe locks) {
        MessagingRepository repository = mock(MessagingRepository.class);
        when(repository.lockCoreUsersInOrder(anyList())).thenAnswer(invocation -> {
            List<Long> ids = List.copyOf(invocation.getArgument(0));
            locks.lockUsers(ids);
            return ids;
        });
        when(repository.lockInternalMembersInOrder(eq(PROJECT_ID), anyList()))
            .thenAnswer(invocation -> {
                List<Long> ids = List.copyOf(invocation.getArgument(1));
                locks.lockMembers(ids);
                return ids.stream().map(id -> new LockedMember(id, 3)).toList();
            });
        return repository;
    }

    private static ProjectSpaceRepository safeProjectSpaces() {
        ProjectSpaceRepository spaces = mock(ProjectSpaceRepository.class);
        when(spaces.findByProjectIdForUpdate(PROJECT_ID)).thenReturn(Optional.of(
            new ProjectSpace(1L, PROJECT_ID, ProjectSpace.Status.ACTIVE, 7L, NOW)
        ));
        return spaces;
    }

    private static CoreProjectMembershipSource safeCoreMemberships(LockProbe locks) {
        CoreProjectMembershipSource source = mock(CoreProjectMembershipSource.class);
        when(source.lockActiveProjectMembersInOrder(eq(PROJECT_ID), anyList()))
            .thenAnswer(invocation -> {
                List<Long> userIds = List.copyOf(invocation.getArgument(1));
                locks.lockUsers(userIds);
                return userIds.stream()
                    .map(userId -> new CoreProjectMemberRole(userId, "PROJECT_VIEWER"))
                    .toList();
            });
        return source;
    }

    private static ProjectAuthorizationApplicationService safeAuthorization() {
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        when(authorization.listAllowedUserIds(
            eq(PROJECT_ID),
            org.mockito.ArgumentMatchers.anyCollection(),
            org.mockito.ArgumentMatchers.anyString(),
            eq("PROJECT")
        )).thenAnswer(invocation -> Set.copyOf(
            (java.util.Collection<Long>) invocation.getArgument(1)
        ));
        return authorization;
    }

    private static WorkspaceAccessContext context(Member actor) {
        return new WorkspaceAccessContext(
            1L,
            actor.userId(),
            PROJECT_ID,
            actor.id(),
            ProjectMembership.MemberType.INTERNAL,
            3,
            NOW.plusSeconds(600)
        );
    }

    private static WorkspaceAccessContext context(Long projectId, Member actor) {
        return new WorkspaceAccessContext(
            1L,
            actor.userId(),
            projectId,
            actor.id(),
            ProjectMembership.MemberType.INTERNAL,
            1,
            NOW.plusSeconds(600)
        );
    }

    private static Member member(long id, long userId, String publicId) {
        return new Member(
            id,
            publicId,
            userId,
            "员工" + userId,
            2,
            NOW.minusSeconds(60)
        );
    }

    private static Conversation discussion() {
        return new Conversation(
            31L,
            CONVERSATION_ID,
            Conversation.Type.PROJECT_DISCUSSION,
            7,
            null,
            null
        );
    }

    private static final class LockProbe {

        private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
        private final ThreadLocal<List<ReentrantLock>> held =
            ThreadLocal.withInitial(ArrayList::new);
        private final Map<String, List<String>> orderByThread = new ConcurrentHashMap<>();

        void lockUsers(List<Long> ids) {
            lock("U", ids);
        }

        void lockMembers(List<Long> ids) {
            lock("M", ids);
        }

        private void lock(String kind, List<Long> ids) {
            List<Long> sorted = ids.stream().distinct().sorted().toList();
            if (!ids.equals(sorted)) {
                throw new AssertionError("lock ids must already be sorted and unique");
            }
            for (Long id : ids) {
                String key = kind + ":" + id;
                ReentrantLock lock = locks.computeIfAbsent(key, ignored -> new ReentrantLock());
                lock.lock();
                held.get().add(lock);
                orderByThread.computeIfAbsent(
                    Thread.currentThread().getName(),
                    ignored -> new CopyOnWriteArrayList<>()
                ).add(key);
            }
        }

        void releaseAll() {
            List<ReentrantLock> acquired = held.get();
            for (int index = acquired.size() - 1; index >= 0; index--) {
                acquired.get(index).unlock();
            }
            acquired.clear();
        }

        void assertEveryThreadUsedCoreUserBeforeMember() {
            assertThat(orderByThread).isNotEmpty();
            orderByThread.values().forEach(order -> {
                int firstMember = firstIndexStartingWith(order, "M:");
                int lastUser = lastIndexStartingWith(order, "U:");
                assertThat(firstMember).isGreaterThan(lastUser);
            });
        }

        void assertEveryThreadUsedExactOrder(List<String> expected) {
            assertThat(orderByThread).hasSize(2);
            orderByThread.values().forEach(order -> assertThat(order).isEqualTo(expected));
        }

        private static int firstIndexStartingWith(List<String> values, String prefix) {
            for (int index = 0; index < values.size(); index++) {
                if (values.get(index).startsWith(prefix)) return index;
            }
            return Integer.MAX_VALUE;
        }

        private static int lastIndexStartingWith(List<String> values, String prefix) {
            for (int index = values.size() - 1; index >= 0; index--) {
                if (values.get(index).startsWith(prefix)) return index;
            }
            return -1;
        }
    }
}
