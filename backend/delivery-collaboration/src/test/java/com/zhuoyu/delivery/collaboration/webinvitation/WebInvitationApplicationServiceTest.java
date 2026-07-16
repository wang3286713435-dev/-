package com.zhuoyu.delivery.collaboration.webinvitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

class WebInvitationApplicationServiceTest {

    @Test
    void createsTwentyFourHourInvitationAndPersistsOnlyDigests() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        when(invitations.isActiveProjectOwner(503L, 7L)).thenReturn(true);
        when(invitations.findAssignableRole(503L, 81L)).thenReturn(Optional.of(
            new WebInvitationRepository.AssignableRole(81L, "EXTERNAL_PARTICIPANT", "受邀外部方", false)
        ));
        when(invitations.isAssignableUnit(503L, 71L)).thenReturn(true);
        when(invitations.insert(any())).thenReturn(91L);
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        ProjectAuditService audit = mock(ProjectAuditService.class);
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            new CollaborationTokenCodec(),
            hasher,
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            audit
        );

        WebInvitationDtos.CreatedResponse response = service.create(
            503L,
            7L,
            new WebInvitationDtos.CreateRequest("张工", "138 0013 8000", 71L, 81L)
        );

        assertThat(response.invitationId()).isEqualTo(91L);
        assertThat(response.activationId()).hasSize(43);
        assertThat(response.expiresAt()).isEqualTo(now.plusSeconds(24 * 60 * 60));
        ArgumentCaptor<WebInvitationRepository.NewInvitation> saved =
            ArgumentCaptor.forClass(WebInvitationRepository.NewInvitation.class);
        verify(invitations).insert(saved.capture());
        assertThat(saved.getValue().tokenHash())
            .hasSize(43)
            .isNotEqualTo(response.activationId());
        assertThat(saved.getValue().phoneHash())
            .isEqualTo(hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"))
            .doesNotContain("13800138000");
        assertThat(saved.getValue().phoneMasked()).isEqualTo("138****8000");
        assertThat(saved.getValue().expiresAt()).isEqualTo(response.expiresAt());
        verify(audit).record(
            503L,
            7L,
            ProjectAuditService.Action.WEB_INVITATION_CREATE,
            ProjectAuditService.Target.WEB_INVITATION,
            91L
        );
    }

    @Test
    void previewsOnlySafeFieldsForAnAvailableInvitation() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        var tokenCodec = new CollaborationTokenCodec();
        String rawToken = tokenCodec.randomToken();
        when(invitations.findPreviewByTokenHash(tokenCodec.sha256(rawToken))).thenReturn(Optional.of(
            new WebInvitationRepository.InvitationPreview(
                503L,
                "C塔项目",
                "张工",
                "138****8000",
                "设计院",
                "受邀外部方",
                now.plusSeconds(3600)
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            tokenCodec,
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        WebInvitationDtos.PreviewResponse response = service.preview(rawToken);

        assertThat(response).isEqualTo(new WebInvitationDtos.PreviewResponse(
            503L,
            "C塔项目",
            "张工",
            "138****8000",
            "设计院",
            "受邀外部方",
            now.plusSeconds(3600)
        ));
        assertThat(response.getClass().getRecordComponents())
            .extracting(component -> component.getName())
            .containsExactly(
                "projectId", "projectName", "inviteeName", "phoneMasked", "unitName", "roleName", "expiresAt"
            );
    }

    @Test
    void previewRejectsInvitationExpiringExactlyNowWithUniformPublicError() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        when(invitations.findPreviewByTokenHash(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.InvitationPreview(
                503L, "C塔项目", "张工", "138****8000", "设计院", "受邀外部方", now
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            tokenCodec,
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.preview(activationId))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE");
            });
    }

    @Test
    void firstActivationCreatesRestrictedExternalAccountAndBothProjectMembershipLayers() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        String phoneHash = hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        ProjectAuditService audit = mock(ProjectAuditService.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 503L, "C塔项目", "张工", phoneHash, 71L, 81L,
                "EXTERNAL_PARTICIPANT", "ISSUED", now.plusSeconds(3600), 7L, false
            )
        ));
        when(accounts.findByNormalizedPhone("+8613800138000")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("StrongPwd!8")).thenReturn("{bcrypt}encoded-password");
        when(accounts.createExternalAccount(any())).thenReturn(42L);
        when(invitations.markActivated(503L, 91L, 42L, now)).thenReturn(true);
        when(accounts.upsertExternalMember(503L, 42L, 71L, 7L)).thenReturn(61L);
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            passwordEncoder,
            Clock.fixed(now, ZoneOffset.UTC),
            audit
        );

        WebInvitationDtos.ActivationResponse response = service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "StrongPwd!8")
        );

        assertThat(response).isEqualTo(new WebInvitationDtos.ActivationResponse(
            42L, 503L, "C塔项目", "COLLAB_EXTERNAL"
        ));
        ArgumentCaptor<WebInvitationAccountGateway.NewExternalAccount> account =
            ArgumentCaptor.forClass(WebInvitationAccountGateway.NewExternalAccount.class);
        verify(accounts).createExternalAccount(account.capture());
        assertThat(account.getValue().username())
            .startsWith("collab_ext_")
            .hasSize(63);
        assertThat(account.getValue().phoneNumber()).isEqualTo("+8613800138000");
        assertThat(account.getValue().passwordHash()).isEqualTo("{bcrypt}encoded-password");
        assertThat(account.getValue().displayName()).isEqualTo("张工");
        InOrder ordered = inOrder(invitations, accounts);
        ordered.verify(invitations).markActivated(503L, 91L, 42L, now);
        ordered.verify(accounts).ensureProjectViewerAccess(42L, 503L, 7L);
        ordered.verify(accounts).upsertExternalMember(503L, 42L, 71L, 7L);
        ordered.verify(accounts).replaceMemberRole(503L, 61L, 81L, 7L);
        verify(audit).record(
            503L,
            42L,
            ProjectAuditService.Action.WEB_INVITATION_ACTIVATE,
            ProjectAuditService.Target.WEB_INVITATION,
            91L
        );
    }

    @Test
    void activeProjectOwnerRevokesOnlyInvitationInsideCurrentProject() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        ProjectAuditService audit = mock(ProjectAuditService.class);
        when(invitations.isActiveProjectOwner(503L, 7L)).thenReturn(true);
        when(invitations.revoke(503L, 91L, now)).thenReturn(true);
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            new CollaborationTokenCodec(),
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            audit
        );

        service.revoke(503L, 7L, 91L);

        verify(invitations).revoke(503L, 91L, now);
        verify(audit).record(
            503L,
            7L,
            ProjectAuditService.Action.WEB_INVITATION_REVOKE,
            ProjectAuditService.Target.WEB_INVITATION,
            91L
        );
    }

    @Test
    void activeProjectOwnerListsOnlyProjectScopedNonSensitiveInvitations() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        when(invitations.isActiveProjectOwner(503L, 7L)).thenReturn(true);
        when(invitations.findAllByProject(503L)).thenReturn(List.of(
            new WebInvitationRepository.ManagementInvitation(
                91L, "张工", "138****8000", "设计院", "受邀外部方",
                "ISSUED", now.plusSeconds(3600), null, null, now.minusSeconds(60)
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            new CollaborationTokenCodec(),
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        List<WebInvitationDtos.ManagementResponse> responses = service.list(503L, 7L);

        assertThat(responses).containsExactly(new WebInvitationDtos.ManagementResponse(
            91L, "张工", "138****8000", "设计院", "受邀外部方",
            "ISSUED", now.plusSeconds(3600), null, null, now.minusSeconds(60)
        ));
        verify(invitations).findAllByProject(503L);
    }

    @Test
    void companyPhoneConflictNeverChangesOrDuplicatesTheCompanyAccount() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 503L, "C塔项目", "张工",
                hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"),
                71L, 81L, "EXTERNAL_PARTICIPANT", "ISSUED", now.plusSeconds(3600), 7L, false
            )
        ));
        when(accounts.findByNormalizedPhone("+8613800138000")).thenReturn(Optional.of(
            new WebInvitationAccountGateway.ExistingAccount(41L, "company-hash", "ACTIVE", "COMPANY")
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            passwordEncoder,
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "StrongPwd!8")
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_COMPANY_ACCOUNT");
            });
        verify(accounts, never()).createExternalAccount(any());
        verify(invitations, never()).markActivated(any(), any(), any(), any());
    }

    @Test
    void existingExternalAccountMustVerifyOriginalPasswordBeforeJoiningAnotherProject() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 504L, "乙项目", "张工",
                hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"),
                null, 82L, "OBSERVER", "ISSUED", now.plusSeconds(3600), 8L, false
            )
        ));
        when(accounts.findByNormalizedPhone("+8613800138000")).thenReturn(Optional.of(
            new WebInvitationAccountGateway.ExistingAccount(
                42L, "{bcrypt}existing-hash", "ACTIVE", "COLLAB_EXTERNAL"
            )
        ));
        when(passwordEncoder.matches("OriginalPwd!8", "{bcrypt}existing-hash")).thenReturn(true);
        when(invitations.markActivated(504L, 91L, 42L, now)).thenReturn(true);
        when(accounts.upsertExternalMember(504L, 42L, null, 8L)).thenReturn(62L);
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            passwordEncoder,
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        WebInvitationDtos.ActivationResponse response = service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "OriginalPwd!8")
        );

        assertThat(response).isEqualTo(new WebInvitationDtos.ActivationResponse(
            42L, 504L, "乙项目", "COLLAB_EXTERNAL"
        ));
        verify(passwordEncoder).matches("OriginalPwd!8", "{bcrypt}existing-hash");
        verify(accounts, never()).createExternalAccount(any());
        verify(passwordEncoder, never()).encode(any());
        verify(accounts).ensureProjectViewerAccess(42L, 504L, 8L);
        verify(accounts).replaceMemberRole(504L, 62L, 82L, 8L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"REVOKED", "ACTIVATED"})
    void revokedAndActivatedInvitationsShareTheSameClosedFailure(String status) {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 503L, "C塔项目", "张工",
                hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"),
                71L, 81L, "EXTERNAL_PARTICIPANT", status, now.plusSeconds(3600), 7L, false
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "StrongPwd!8")
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE");
            });
        verifyNoInteractions(accounts);
    }

    @Test
    void phoneMismatchUsesTheSameClosedFailureAndDoesNotProbeAccounts() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 503L, "C塔项目", "张工",
                hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"),
                71L, 81L, "EXTERNAL_PARTICIPANT", "ISSUED", now.plusSeconds(3600), 7L, false
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13900139000", "张工", "StrongPwd!8")
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE");
            });
        verifyNoInteractions(accounts);
    }

    @Test
    void nonOwnerCannotCreateInvitationEvenWhenSupplyingAnotherUsersId() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        when(invitations.isActiveProjectOwner(503L, 99L)).thenReturn(false);
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            new CollaborationTokenCodec(),
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.create(
            503L,
            99L,
            new WebInvitationDtos.CreateRequest("张工", "13800138000", 71L, 81L)
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_OWNER_REQUIRED");
            });
        verify(invitations, never()).insert(any());
    }

    @Test
    void customTeamManagementRoleCannotBeAssignedToExternalInvitee() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        when(invitations.isActiveProjectOwner(503L, 7L)).thenReturn(true);
        when(invitations.findAssignableRole(503L, 88L)).thenReturn(Optional.of(
            new WebInvitationRepository.AssignableRole(88L, "CUSTOM_COORDINATOR", "协同管理员", true)
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            new CollaborationTokenCodec(),
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.create(
            503L,
            7L,
            new WebInvitationDtos.CreateRequest("张工", "13800138000", null, 88L)
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_ROLE_FORBIDDEN");
            });
        verify(invitations, never()).insert(any());
    }

    @Test
    void roleWithProjectOrOrganizationalDataScopeCannotBeAssignedToExternalInvitee() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        when(invitations.isActiveProjectOwner(503L, 7L)).thenReturn(true);
        when(invitations.findAssignableRole(503L, 89L)).thenReturn(Optional.of(
            new WebInvitationRepository.AssignableRole(
                89L,
                "EXTERNAL_PROJECT_READER",
                "项目级外部查看人",
                false,
                true
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            mock(WebInvitationAccountGateway.class),
            new CollaborationTokenCodec(),
            new ProviderSubjectHasher("test-web-invitation-pepper"),
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.create(
            503L,
            7L,
            new WebInvitationDtos.CreateRequest("张工", "13800138000", null, 89L)
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_ROLE_FORBIDDEN");
            });
        verify(invitations, never()).insert(any());
    }

    @Test
    void activationRechecksRolePermissionsAndClosesIfTeamManagementWasAddedLater() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 503L, "C塔项目", "张工",
                hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"),
                71L, 88L, "CUSTOM_COORDINATOR", "ISSUED", now.plusSeconds(3600), 7L, true
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "StrongPwd!8")
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE");
            });
        verifyNoInteractions(accounts);
    }

    @Test
    void activationRechecksRoleDataScopeAndClosesIfRestrictedScopeWasAddedLater() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L,
                503L,
                "C塔项目",
                "张工",
                hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"),
                71L,
                89L,
                "EXTERNAL_PROJECT_READER",
                "ISSUED",
                now.plusSeconds(3600),
                7L,
                false,
                true
            )
        ));
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            mock(PasswordEncoder.class),
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "StrongPwd!8")
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_UNAVAILABLE");
            });
        verifyNoInteractions(accounts);
    }

    @Test
    void concurrentPhoneAccountInsertConflictBecomesControlledRollbackFailure() {
        Instant now = Instant.parse("2026-07-13T08:00:00Z");
        var tokenCodec = new CollaborationTokenCodec();
        String activationId = tokenCodec.randomToken();
        var hasher = new ProviderSubjectHasher("test-web-invitation-pepper");
        WebInvitationRepository invitations = mock(WebInvitationRepository.class);
        WebInvitationAccountGateway accounts = mock(WebInvitationAccountGateway.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        when(invitations.findForUpdate(tokenCodec.sha256(activationId))).thenReturn(Optional.of(
            new WebInvitationRepository.ActivationInvitation(
                91L, 503L, "C塔项目", "张工",
                hasher.hash("PHONE", "COLLAB_WEB_INVITATION", "+8613800138000"),
                71L, 81L, "EXTERNAL_PARTICIPANT", "ISSUED", now.plusSeconds(3600), 7L, false
            )
        ));
        when(accounts.findByNormalizedPhone("+8613800138000")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("StrongPwd!8")).thenReturn("{bcrypt}encoded-password");
        when(accounts.createExternalAccount(any())).thenThrow(new DuplicateKeyException("sensitive raw SQL"));
        var service = new WebInvitationApplicationService(
            invitations,
            accounts,
            tokenCodec,
            hasher,
            new PhoneNumberNormalizer(),
            passwordEncoder,
            Clock.fixed(now, ZoneOffset.UTC),
            mock(ProjectAuditService.class)
        );

        assertThatThrownBy(() -> service.activate(
            activationId,
            new WebInvitationDtos.ActivationRequest("13800138000", "张工", "StrongPwd!8")
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLAB_WEB_INVITATION_ACCOUNT_CONFLICT");
                assertThat(exception.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(exception.getMessage()).doesNotContain("SQL", "phone", "13800138000");
            });
        verify(invitations, never()).markActivated(any(), any(), any(), any());
        verify(accounts, never()).ensureProjectViewerAccess(any(), any(), any());
        verify(accounts, never()).upsertExternalMember(any(), any(), any(), any());
    }
}
