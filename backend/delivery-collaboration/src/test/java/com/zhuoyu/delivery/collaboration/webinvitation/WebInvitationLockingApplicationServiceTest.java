package com.zhuoyu.delivery.collaboration.webinvitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectTeamWriteGuard;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class WebInvitationLockingApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-13T08:00:00Z");

    private WebInvitationRepository invitations;
    private WebInvitationAccountGateway accounts;
    private ProjectTeamWriteGuard writeGuard;
    private ProjectSpaceRepository projectSpaces;
    private PasswordEncoder passwordEncoder;
    private CollaborationTokenCodec tokenCodec;
    private ProviderSubjectHasher subjectHasher;
    private WebInvitationApplicationService service;

    @BeforeEach
    void setUp() {
        invitations = mock(WebInvitationRepository.class);
        accounts = mock(WebInvitationAccountGateway.class);
        writeGuard = mock(ProjectTeamWriteGuard.class);
        projectSpaces = mock(ProjectSpaceRepository.class);
        passwordEncoder = mock(PasswordEncoder.class);
        tokenCodec = new CollaborationTokenCodec();
        subjectHasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            subjectHasher,
            new PhoneNumberNormalizer(),
            passwordEncoder,
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(ProjectAuditService.class),
            writeGuard,
            projectSpaces,
            noOpTransactionManager()
        );
    }

    @Test
    void createUsesRealtimeWriteGuardThenLocksRoleAndUnitInStableOrder() {
        when(invitations.findAssignableRoleForUpdate(503L, 81L)).thenReturn(Optional.of(
            new WebInvitationRepository.AssignableRole(81L, "EXTERNAL_PARTICIPANT", "受邀外部方", false)
        ));
        when(invitations.isAssignableUnitForUpdate(503L, 71L)).thenReturn(true);
        when(invitations.insert(any())).thenReturn(91L);

        service.create(
            503L,
            7L,
            new WebInvitationDtos.CreateRequest("张工", "13800138000", 71L, 81L)
        );

        InOrder order = inOrder(writeGuard, invitations);
        order.verify(writeGuard).requireManager(7L, 503L);
        order.verify(invitations).findAssignableRoleForUpdate(503L, 81L);
        order.verify(invitations).isAssignableUnitForUpdate(503L, 71L);
        order.verify(invitations).insert(any());
    }

    @Test
    void listAlsoUsesRealtimeWriteGuardAndNeverHasAnActivationIdField() {
        when(invitations.findAllByProject(503L)).thenReturn(List.of(
            new WebInvitationRepository.ManagementInvitation(
                91L, "张工", "138****8000", "设计院", "受邀外部方",
                "ISSUED", NOW.plusSeconds(3600), null, null, NOW
            )
        ));

        List<WebInvitationDtos.ManagementResponse> responses = service.list(503L, 7L);

        verify(writeGuard).requireManager(7L, 503L);
        assertThat(responses).hasSize(1);
        assertThat(WebInvitationDtos.ManagementResponse.class.getRecordComponents())
            .extracting(component -> component.getName())
            .doesNotContain("activationId", "token", "tokenHash");
    }

    @Test
    void revokeUsesRealtimeWriteGuardThenLocksTheScopedInvitationBeforeChangingIt() {
        when(invitations.findByProjectAndIdForUpdate(503L, 91L)).thenReturn(Optional.of(
            new WebInvitationRepository.InvitationState(91L, "ISSUED", NOW.plusSeconds(3600), null, null)
        ));
        when(invitations.revoke(503L, 91L, NOW)).thenReturn(true);

        service.revoke(503L, 7L, 91L);

        InOrder order = inOrder(writeGuard, invitations);
        order.verify(writeGuard).requireManager(7L, 503L);
        order.verify(invitations).findByProjectAndIdForUpdate(503L, 91L);
        order.verify(invitations).revoke(503L, 91L, NOW);
    }

    @Test
    void activationLocksProjectBeforeSpaceInvitationRoleAndUnit() {
        String activationId = tokenCodec.randomToken();
        String tokenHash = tokenCodec.sha256(activationId);
        String phoneHash = subjectHasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000");
        when(invitations.findProjectIdByTokenHash(tokenHash)).thenReturn(Optional.of(503L));
        when(projectSpaces.findByProjectIdForUpdate(503L)).thenReturn(Optional.of(
            new ProjectSpace(1L, 503L, ProjectSpace.Status.ACTIVE, 7L, NOW.minusSeconds(60))
        ));
        when(invitations.isActiveCoreProjectForUpdate(503L)).thenReturn(true);
        when(invitations.findForUpdate(503L, tokenHash)).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 503L, "C塔项目", "张工", phoneHash, 71L, 81L,
                "ISSUED", NOW.plusSeconds(3600), null, null, 7L
            )
        ));
        when(invitations.findAssignableRoleForUpdate(503L, 81L)).thenReturn(Optional.of(
            new WebInvitationRepository.AssignableRole(81L, "EXTERNAL_PARTICIPANT", "受邀外部方", false)
        ));
        when(invitations.isAssignableUnitForUpdate(503L, 71L)).thenReturn(true);
        var existingAccount = new WebInvitationAccountGateway.ExistingAccount(
            42L, "{bcrypt}existing", "ACTIVE", "COLLAB_EXTERNAL"
        );
        when(accounts.findByNormalizedPhone("+8613800138000"))
            .thenReturn(Optional.of(existingAccount));
        when(accounts.lockByIdAndNormalizedPhoneForActivation(
            42L,
            "+8613800138000"
        )).thenReturn(Optional.of(existingAccount));
        when(passwordEncoder.matches("OriginalPwd!8", "{bcrypt}existing")).thenReturn(true);
        when(invitations.markActivated(503L, 91L, 42L, NOW)).thenReturn(true);
        when(accounts.upsertExternalMember(503L, 42L, 71L, 7L)).thenReturn(61L);

        WebInvitationDtos.ActivationResponse response = service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "OriginalPwd!8")
        );

        assertThat(response.projectId()).isEqualTo(503L);
        InOrder order = inOrder(invitations, projectSpaces);
        order.verify(invitations).findProjectIdByTokenHash(tokenHash);
        order.verify(invitations).isActiveCoreProjectForUpdate(503L);
        order.verify(projectSpaces).findByProjectIdForUpdate(503L);
        order.verify(invitations).findForUpdate(503L, tokenHash);
        order.verify(invitations).findAssignableRoleForUpdate(503L, 81L);
        order.verify(invitations).isAssignableUnitForUpdate(503L, 71L);
    }

    @Test
    void unavailableCoreProjectStopsBeforeSpaceInvitationAndAccountSideEffects() {
        String activationId = tokenCodec.randomToken();
        String tokenHash = tokenCodec.sha256(activationId);
        when(invitations.findProjectIdByTokenHash(tokenHash)).thenReturn(Optional.of(503L));
        when(projectSpaces.findByProjectIdForUpdate(503L)).thenReturn(Optional.of(
            new ProjectSpace(1L, 503L, ProjectSpace.Status.ACTIVE, 7L, NOW.minusSeconds(60))
        ));
        when(invitations.isActiveCoreProjectForUpdate(503L)).thenReturn(false);

        assertThatThrownBy(() -> service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "StrongPwd!8")
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE")
        );

        InOrder order = inOrder(invitations, projectSpaces);
        order.verify(invitations).findProjectIdByTokenHash(tokenHash);
        order.verify(invitations).isActiveCoreProjectForUpdate(503L);
        verify(projectSpaces, never()).findByProjectIdForUpdate(any());
        verify(invitations, never()).findForUpdate(any(), any());
        verifyNoInteractions(accounts);
    }

    private static PlatformTransactionManager noOpTransactionManager() {
        return new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };
    }
}
