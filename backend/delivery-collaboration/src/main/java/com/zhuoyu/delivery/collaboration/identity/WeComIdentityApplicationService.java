package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationDtos.LaunchRequest;
import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.application.InMemoryCollaborationStore;
import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.WeComCallbackResult;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.WeComStartRequest;
import com.zhuoyu.delivery.collaboration.identity.IdentityDtos.WeComStartResult;
import com.zhuoyu.delivery.collaboration.identity.provider.WeComApiClient;
import com.zhuoyu.delivery.collaboration.identity.repository.ProjectInvitationRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class WeComIdentityApplicationService {

    private static final Duration OAUTH_STATE_TTL = Duration.ofMinutes(5);
    private final WeComApiClient wecom;
    private final ProviderIdentityBindingApplicationService bindings;
    private final CollaborationApplicationService collaboration;
    private final ProjectInvitationRepository invitations;
    private final InMemoryCollaborationStore store;
    private final CollaborationTokenCodec tokenCodec;
    private final CollaborationIdentityProperties identityProperties;
    private final CollaborationProperties collaborationProperties;
    private final Clock clock;

    public WeComIdentityApplicationService(
        WeComApiClient wecom,
        ProviderIdentityBindingApplicationService bindings,
        CollaborationApplicationService collaboration,
        ProjectInvitationRepository invitations,
        InMemoryCollaborationStore store,
        CollaborationTokenCodec tokenCodec,
        CollaborationIdentityProperties identityProperties,
        CollaborationProperties collaborationProperties,
        Clock clock
    ) {
        this.wecom = wecom;
        this.bindings = bindings;
        this.collaboration = collaboration;
        this.invitations = invitations;
        this.store = store;
        this.tokenCodec = tokenCodec;
        this.identityProperties = identityProperties;
        this.collaborationProperties = collaborationProperties;
        this.clock = clock;
    }

    public WeComStartResult start(WeComStartRequest request) {
        if (request == null) {
            throw invalidState();
        }
        Instant now = clock.instant();
        String invitationHash = null;
        Long projectId;
        String target;
        Long jobId;
        Instant stateExpiry = now.plus(OAUTH_STATE_TTL);
        boolean invitationMode = hasText(request.invitationToken());
        boolean hasScopedParameters = request.projectId() != null || hasText(request.target()) || request.jobId() != null;
        if (invitationMode && hasScopedParameters) {
            throw invalidState();
        }
        if (invitationMode) {
            invitationHash = tokenCodec.sha256(request.invitationToken());
            var invitation = invitations.findByTokenHash(invitationHash)
                .orElseThrow(this::invalidInvitation);
            if (invitation.provider() != CollaborationIdentityProvider.WECOM
                || !"ISSUED".equals(invitation.status())
                || !invitation.expiresAt().isAfter(now)) {
                throw invalidInvitation();
            }
            projectId = invitation.projectId();
            target = invitation.target();
            jobId = invitation.jobId();
            if (invitation.expiresAt().isBefore(stateExpiry)) {
                stateExpiry = invitation.expiresAt();
            }
        } else {
            if (request.projectId() == null
                || request.jobId() == null
                || !"BIM".equalsIgnoreCase(request.target())) {
                throw invalidState();
            }
            var resolved = collaboration.resolveLaunchTarget(request.projectId(), request.target(), request.jobId());
            projectId = request.projectId();
            target = resolved.target();
            jobId = resolved.jobId();
        }
        if ("BIM".equals(target) && jobId == null) {
            throw invalidInvitation();
        }
        String state = tokenCodec.randomOAuthState();
        var authorizeUri = wecom.authorizeUri(state);
        store.saveOAuthState(tokenCodec.sha256(state), new InMemoryCollaborationStore.OAuthState(
            invitationHash,
            projectId,
            target,
            jobId,
            stateExpiry
        ), now);
        return new WeComStartResult(authorizeUri, state, stateExpiry);
    }

    public WeComCallbackResult callback(String code, String state, String cookieState) {
        if (!hasText(state)
            || !hasText(cookieState)
            || !constantTimeEquals(state, cookieState)
            || !state.matches("[0-9a-f]{64}")) {
            throw invalidState();
        }
        var oauthState = store.consumeOAuthState(tokenCodec.sha256(state), clock.instant())
            .orElseThrow(this::invalidState);
        var identity = wecom.exchangeCode(code);
        if (identity.status() != null && identity.status() != 1) {
            throw new BusinessException(
                "COLLABORATION_WECOM_MEMBER_INACTIVE",
                "企业微信成员已停用",
                HttpStatus.FORBIDDEN
            );
        }
        String tenantKey = identityProperties.getWecom().getCorpId();
        if (!hasText(tenantKey)) {
            throw new BusinessException(
                "COLLABORATION_WECOM_NOT_CONFIGURED",
                "企业微信身份服务尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        Long userId;
        if (oauthState.invitationTokenHash() != null) {
            var verified = bindings.consumeHashedInvitation(
                CollaborationIdentityProvider.WECOM,
                tenantKey,
                identity.userId(),
                oauthState.invitationTokenHash(),
                identity.mobile()
            );
            if (!Objects.equals(verified.projectId(), oauthState.projectId())
                || !Objects.equals(verified.target(), oauthState.target())
                || !Objects.equals(verified.jobId(), oauthState.jobId())) {
                throw new BusinessException(
                    "COLLABORATION_PROJECT_SCOPE_VIOLATION",
                    "企业微信登录上下文与邀请范围不一致",
                    HttpStatus.FORBIDDEN
                );
            }
            userId = verified.userId();
        } else {
            userId = bindings.resolveOrBindWeComIdentity(
                tenantKey,
                identity.userId(),
                identity.mobile(),
                oauthState.projectId()
            );
        }
        var issued = collaboration.issueLaunchForVerifiedUser(
            userId,
            oauthState.projectId(),
            new LaunchRequest(oauthState.target(), oauthState.jobId())
        );
        return new WeComCallbackResult(publicBaseUrl() + "/launch#launchId=" + issued.launchId());
    }

    private BusinessException invalidState() {
        return new BusinessException(
            "COLLABORATION_WECOM_STATE_INVALID",
            "企业微信登录状态无效、已过期或已使用",
            HttpStatus.UNAUTHORIZED
        );
    }

    private BusinessException invalidInvitation() {
        return new BusinessException(
            "COLLABORATION_INVITATION_INVALID",
            "邀请无效、已过期或已使用",
            HttpStatus.UNAUTHORIZED
        );
    }

    private boolean constantTimeEquals(String first, String second) {
        return MessageDigest.isEqual(
            first.getBytes(StandardCharsets.US_ASCII),
            second.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private String publicBaseUrl() {
        String value = collaborationProperties.getPublicBaseUrl();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
