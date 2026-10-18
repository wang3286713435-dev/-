package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.InvitationRequest;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.InvitationResponse;
import com.zhuoyu.delivery.collaboration.identity.repository.ProjectInvitationRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectInvitationApplicationService {

    private static final Duration INVITATION_TTL = Duration.ofMinutes(30);
    private final CollaborationApplicationService collaboration;
    private final UserAccountRepository users;
    private final ProjectAccessApplicationService projectAccess;
    private final ProjectInvitationRepository invitations;
    private final CollaborationTokenCodec tokenCodec;
    private final ProviderSubjectHasher subjectHasher;
    private final PhoneNumberNormalizer phoneNormalizer;
    private final Clock clock;

    public ProjectInvitationApplicationService(
        CollaborationApplicationService collaboration,
        UserAccountRepository users,
        ProjectAccessApplicationService projectAccess,
        ProjectInvitationRepository invitations,
        CollaborationTokenCodec tokenCodec,
        ProviderSubjectHasher subjectHasher,
        PhoneNumberNormalizer phoneNormalizer,
        Clock clock
    ) {
        this.collaboration = collaboration;
        this.users = users;
        this.projectAccess = projectAccess;
        this.invitations = invitations;
        this.tokenCodec = tokenCodec;
        this.subjectHasher = subjectHasher;
        this.phoneNormalizer = phoneNormalizer;
        this.clock = clock;
    }

    public InvitationResponse createInvitation(
        Long projectId,
        String workspaceSession,
        InvitationRequest request
    ) {
        var admin = collaboration.requireProjectAdminWorkspace(projectId, workspaceSession);
        String phone = request == null || request.phoneNumber() == null ? "" : request.phoneNumber().trim();
        if (phone.isBlank() || phone.length() > 32) {
            throw new BusinessException("COLLABORATION_INVITEE_PHONE_INVALID", "受邀手机号无效", HttpStatus.BAD_REQUEST);
        }
        UserAccount invitee = users.findByPhoneNumber(phone)
            .filter(this::isActive)
            .orElseThrow(() -> new BusinessException(
                "COLLABORATION_INVITEE_NOT_FOUND",
                "未找到可邀请的在职员工账号",
                HttpStatus.NOT_FOUND
            ));
        try {
            projectAccess.requireAccessibleProject(invitee.id(), projectId);
        } catch (BusinessException exception) {
            throw new BusinessException(
                "COLLABORATION_INVITEE_NOT_PROJECT_MEMBER",
                "该员工尚未加入当前项目",
                HttpStatus.CONFLICT
            );
        }
        CollaborationIdentityProvider provider = CollaborationIdentityProvider.from(request.provider());
        String target = request.target() == null ? "" : request.target().trim().toUpperCase(Locale.ROOT);
        var resolvedTarget = collaboration.resolveLaunchTarget(projectId, target, request.jobId());

        String rawToken = tokenCodec.randomToken();
        Instant expiresAt = clock.instant().plus(INVITATION_TTL);
        String normalizedPhone = phoneNormalizer.normalizeCorePhone(invitee.phoneNumber());
        String phoneHash = subjectHasher.hash("PHONE", "COLLABORATION_INVITATION", normalizedPhone);
        invitations.insert(new ProjectInvitationRepository.NewInvitation(
            tokenCodec.sha256(rawToken),
            projectId,
            invitee.id(),
            phoneHash,
            provider,
            resolvedTarget.target(),
            resolvedTarget.jobId(),
            expiresAt,
            admin.userId()
        ));
        String entryPath = provider == CollaborationIdentityProvider.WECHAT_MINIPROGRAM
            ? "pages/viewer/index?invitationToken=" + rawToken
            : "/wecom-entry#invitationToken=" + rawToken;
        return new InvitationResponse(rawToken, expiresAt, entryPath);
    }

    private boolean isActive(UserAccount user) {
        return "ACTIVE".equalsIgnoreCase(user.status());
    }
}
