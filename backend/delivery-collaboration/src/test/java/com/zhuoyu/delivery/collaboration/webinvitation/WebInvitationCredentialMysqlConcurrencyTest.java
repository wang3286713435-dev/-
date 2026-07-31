package com.zhuoyu.delivery.collaboration.webinvitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamWriteGuard;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

class WebInvitationCredentialMysqlConcurrencyTest {

    @Test
    @EnabledIfEnvironmentVariable(
        named = "COLLAB_MSG1_TEST_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:33378/delivery_platform_collab_msg1_.*"
    )
    void passwordUpdateWinsBeforeActivationUserLockAndOldPasswordProducesZeroWrites()
        throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
            requiredEnvironment("COLLAB_MSG1_TEST_URL"),
            requiredEnvironment("COLLAB_MSG1_TEST_USERNAME"),
            requiredEnvironment("COLLAB_MSG1_TEST_PASSWORD")
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        var transactionManager = new DataSourceTransactionManager(dataSource);
        String phone = "+8613800990001";
        String username = "collab_ext_race_" + System.nanoTime();
        jdbc.update("DELETE FROM core_users WHERE phone_number = ?", phone);
        var realAccounts = new JdbcWebInvitationAccountGateway(
            named,
            new AuthorizationMutationLockService(
                new JdbcAuthorizationMutationLockRepository(named)
            )
        );
        Long userId = realAccounts.createExternalAccount(
            new WebInvitationAccountGateway.NewExternalAccount(
                username,
                phone,
                "{bcrypt}old-hash",
                "Credential Race",
                1L
            )
        );
        WebInvitationAccountGateway accounts = spy(realAccounts);
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        ProjectSpaceRepository projectSpaces = mock(ProjectSpaceRepository.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        var tokenCodec = new CollaborationTokenCodec();
        var subjectHasher = new ProviderSubjectHasher(
            "test-web-invitation-pepper"
        );
        String activationId = tokenCodec.randomToken();
        String tokenHash = tokenCodec.sha256(activationId);
        Instant now = Instant.parse("2026-07-31T06:00:00Z");
        when(invitations.findProjectIdByTokenHash(tokenHash))
            .thenReturn(Optional.of(1L));
        when(invitations.isActiveCoreProjectForUpdate(1L)).thenReturn(true);
        when(projectSpaces.findByProjectIdForUpdate(1L)).thenReturn(Optional.of(
            new ProjectSpace(1L, 1L, ProjectSpace.Status.ACTIVE, 1L, now)
        ));
        when(invitations.findForUpdate(1L, tokenHash)).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                991L,
                1L,
                "密码竞态项目",
                "外部用户",
                subjectHasher.hash(
                    "PHONE",
                    "COLLAB_WEB_INVITATION",
                    phone
                ),
                null,
                991L,
                "ISSUED",
                now.plusSeconds(3600),
                null,
                null,
                1L
            )
        ));
        when(invitations.findAssignableRoleForUpdate(1L, 991L))
            .thenReturn(Optional.of(new WebInvitationRepository.AssignableRole(
                991L,
                "OBSERVER",
                "观察者",
                false
            )));
        CountDownLatch snapshotRead = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            snapshotRead.countDown();
            return result;
        }).when(accounts).findByNormalizedPhone(phone);
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            subjectHasher,
            new PhoneNumberNormalizer(),
            passwordEncoder,
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            mock(ProjectTeamWriteGuard.class),
            projectSpaces,
            transactionManager
        );
        CountDownLatch passwordRowHeld = new CountDownLatch(1);
        CountDownLatch releasePasswordUpdate = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var updater = executor.submit(() -> {
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    jdbc.update("""
                        UPDATE core_users
                        SET password_hash = '{bcrypt}new-hash'
                        WHERE id = ?
                        """, userId);
                    passwordRowHeld.countDown();
                    await(releasePasswordUpdate);
                });
                return true;
            });
            assertThat(passwordRowHeld.await(2, TimeUnit.SECONDS)).isTrue();
            var activation = executor.submit(() -> {
                try {
                    service.activate(
                        activationId,
                        new WebInvitationDtos.ActivationRequest(
                            "13800990001",
                            "外部用户",
                            "OldPassword!8"
                        )
                    );
                    return "ACCEPTED";
                } catch (BusinessException exception) {
                    return exception.getCode();
                }
            });
            assertThat(snapshotRead.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> activation.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);
            releasePasswordUpdate.countDown();
            assertThat(updater.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(activation.get(5, TimeUnit.SECONDS))
                .isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE");
        } finally {
            releasePasswordUpdate.countDown();
        }

        verify(passwordEncoder).matches(
            "OldPassword!8",
            "{bcrypt}new-hash"
        );
        verify(invitations, never()).markActivated(any(), any(), any(), any());
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM core_user_project_roles
            WHERE user_id = ?
            """, Integer.class, userId)).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_project_members
            WHERE user_id = ?
            """, Integer.class, userId)).isZero();
        jdbc.update("DELETE FROM core_users WHERE id = ?", userId);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for test latch");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
