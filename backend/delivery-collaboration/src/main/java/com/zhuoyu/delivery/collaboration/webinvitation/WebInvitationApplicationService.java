package com.zhuoyu.delivery.collaboration.webinvitation;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WebInvitationApplicationService {

    private static final Duration INVITATION_TTL = Duration.ofHours(24);
    private static final Set<String> FORBIDDEN_EXTERNAL_ROLES = Set.of("PROJECT_OWNER", "PROJECT_ADMIN");

    private final WebInvitationRepository invitations;
    private final WebInvitationAccountGateway accounts;
    private final CollaborationTokenCodec tokenCodec;
    private final ProviderSubjectHasher subjectHasher;
    private final PhoneNumberNormalizer phoneNormalizer;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;
    private final ProjectAuditService audit;

    public WebInvitationApplicationService(
        WebInvitationRepository invitations,
        WebInvitationAccountGateway accounts,
        CollaborationTokenCodec tokenCodec,
        ProviderSubjectHasher subjectHasher,
        PhoneNumberNormalizer phoneNormalizer,
        PasswordEncoder passwordEncoder,
        Clock clock,
        ProjectAuditService audit
    ) {
        this.invitations = invitations;
        this.accounts = accounts;
        this.tokenCodec = tokenCodec;
        this.subjectHasher = subjectHasher;
        this.phoneNormalizer = phoneNormalizer;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public WebInvitationDtos.CreatedResponse create(
        Long projectId,
        Long actorUserId,
        WebInvitationDtos.CreateRequest request
    ) {
        requireId(projectId, "COLLAB_WEB_INVITATION_PROJECT_REQUIRED", "项目不能为空");
        requireId(actorUserId, "COLLAB_WEB_INVITATION_ACTOR_REQUIRED", "邀请人不能为空");
        requireActiveProjectOwner(projectId, actorUserId);
        if (request == null) {
            throw badRequest("COLLAB_WEB_INVITATION_REQUEST_REQUIRED", "邀请信息不能为空");
        }
        String inviteeName = requireText(request.inviteeName(), 128, "受邀人姓名无效");
        String normalizedPhone = phoneNormalizer.normalizeCorePhone(request.phoneNumber());
        var role = invitations.findAssignableRole(projectId, request.roleId())
            .orElseThrow(() -> badRequest("COLLAB_WEB_INVITATION_ROLE_INVALID", "当前项目角色无效"));
        if (FORBIDDEN_EXTERNAL_ROLES.contains(role.code())
            || role.teamManagementAllowed()
            || role.restrictedDataScopePresent()) {
            throw new BusinessException(
                "COLLAB_WEB_INVITATION_ROLE_FORBIDDEN",
                "外部成员不能成为项目负责人",
                HttpStatus.FORBIDDEN
            );
        }
        if (request.unitId() != null && !invitations.isAssignableUnit(projectId, request.unitId())) {
            throw badRequest("COLLAB_WEB_INVITATION_UNIT_INVALID", "当前项目单位无效");
        }

        String rawToken = tokenCodec.randomToken();
        Instant expiresAt = clock.instant().plus(INVITATION_TTL);
        Long invitationId = invitations.insert(new WebInvitationRepository.NewInvitation(
            tokenCodec.sha256(rawToken),
            projectId,
            inviteeName,
            subjectHasher.hash("PHONE", "COLLAB_WEB_INVITATION", normalizedPhone),
            maskPhone(normalizedPhone),
            request.unitId(),
            role.id(),
            expiresAt,
            actorUserId
        ));
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.WEB_INVITATION_CREATE,
            ProjectAuditService.Target.WEB_INVITATION,
            invitationId
        );
        return new WebInvitationDtos.CreatedResponse(invitationId, rawToken, expiresAt);
    }

    public WebInvitationDtos.PreviewResponse preview(String activationId) {
        if (!isTokenShapeValid(activationId)) {
            throw invitationUnavailable();
        }
        WebInvitationRepository.InvitationPreview preview = invitations
            .findPreviewByTokenHash(tokenCodec.sha256(activationId))
            .filter(candidate -> candidate.expiresAt() != null && candidate.expiresAt().isAfter(clock.instant()))
            .orElseThrow(WebInvitationApplicationService::invitationUnavailable);
        return new WebInvitationDtos.PreviewResponse(
            preview.projectId(),
            preview.projectName(),
            preview.inviteeName(),
            preview.phoneMasked(),
            preview.unitName(),
            preview.roleName(),
            preview.expiresAt()
        );
    }

    @Transactional
    public void revoke(Long projectId, Long actorUserId, Long invitationId) {
        requireId(projectId, "COLLAB_WEB_INVITATION_PROJECT_REQUIRED", "项目不能为空");
        requireId(actorUserId, "COLLAB_WEB_INVITATION_ACTOR_REQUIRED", "操作人不能为空");
        requireId(invitationId, "COLLAB_WEB_INVITATION_ID_REQUIRED", "邀请编号不能为空");
        requireActiveProjectOwner(projectId, actorUserId);
        if (!invitations.revoke(projectId, invitationId, clock.instant())) {
            throw invitationUnavailable();
        }
        audit.record(
            projectId,
            actorUserId,
            ProjectAuditService.Action.WEB_INVITATION_REVOKE,
            ProjectAuditService.Target.WEB_INVITATION,
            invitationId
        );
    }

    public List<WebInvitationDtos.ManagementResponse> list(Long projectId, Long actorUserId) {
        requireId(projectId, "COLLAB_WEB_INVITATION_PROJECT_REQUIRED", "项目不能为空");
        requireId(actorUserId, "COLLAB_WEB_INVITATION_ACTOR_REQUIRED", "操作人不能为空");
        requireActiveProjectOwner(projectId, actorUserId);
        return invitations.findAllByProject(projectId).stream()
            .map(invitation -> new WebInvitationDtos.ManagementResponse(
                invitation.id(),
                invitation.inviteeName(),
                invitation.phoneMasked(),
                invitation.unitName(),
                invitation.roleName(),
                invitation.status(),
                invitation.expiresAt(),
                invitation.activatedAt(),
                invitation.revokedAt(),
                invitation.createdAt()
            ))
            .toList();
    }

    @Transactional
    public WebInvitationDtos.ActivationResponse activate(
        String activationId,
        WebInvitationDtos.ActivationRequest request
    ) {
        if (!isTokenShapeValid(activationId) || request == null) {
            throw invitationUnavailable();
        }
        Instant now = clock.instant();
        WebInvitationRepository.ActivationInvitation invitation = invitations
            .findForUpdate(tokenCodec.sha256(activationId))
            .filter(candidate -> "ISSUED".equals(candidate.status()))
            .filter(candidate -> candidate.expiresAt() != null && candidate.expiresAt().isAfter(now))
            .filter(candidate -> !FORBIDDEN_EXTERNAL_ROLES.contains(candidate.roleCode()))
            .filter(candidate -> !candidate.teamManagementAllowed())
            .filter(candidate -> !candidate.restrictedDataScopePresent())
            .orElseThrow(WebInvitationApplicationService::invitationUnavailable);

        String normalizedPhone;
        try {
            normalizedPhone = phoneNormalizer.normalizeCorePhone(request.phoneNumber());
        } catch (BusinessException exception) {
            throw invitationUnavailable();
        }
        String submittedPhoneHash = subjectHasher.hash("PHONE", "COLLAB_WEB_INVITATION", normalizedPhone);
        if (!constantTimeEquals(submittedPhoneHash, invitation.phoneHash())) {
            throw invitationUnavailable();
        }
        String password = request.password() == null ? "" : request.password();
        if (password.isBlank() || password.length() > 256) {
            throw invitationUnavailable();
        }
        String displayName = requireText(request.displayName(), 128, "展示名无效");

        Long userId = accounts.findByNormalizedPhone(normalizedPhone)
            .map(account -> requireExistingExternalAccount(account, password))
            .orElseGet(() -> createExternalAccount(
                normalizedPhone,
                submittedPhoneHash,
                password,
                displayName,
                invitation.createdBy()
            ));

        if (!invitations.markActivated(invitation.projectId(), invitation.id(), userId, now)) {
            throw invitationUnavailable();
        }
        accounts.ensureProjectViewerAccess(userId, invitation.projectId(), invitation.createdBy());
        Long memberId = accounts.upsertExternalMember(
            invitation.projectId(),
            userId,
            invitation.unitId(),
            invitation.createdBy()
        );
        accounts.replaceMemberRole(
            invitation.projectId(),
            memberId,
            invitation.roleId(),
            invitation.createdBy()
        );
        audit.record(
            invitation.projectId(),
            userId,
            ProjectAuditService.Action.WEB_INVITATION_ACTIVATE,
            ProjectAuditService.Target.WEB_INVITATION,
            invitation.id()
        );
        return new WebInvitationDtos.ActivationResponse(
            userId,
            invitation.projectId(),
            invitation.projectName(),
            "COLLAB_EXTERNAL"
        );
    }

    private Long requireExistingExternalAccount(
        WebInvitationAccountGateway.ExistingAccount account,
        String rawPassword
    ) {
        if ("COMPANY".equals(account.accountType())) {
            throw new BusinessException(
                "COLLAB_WEB_INVITATION_COMPANY_ACCOUNT",
                "该手机号已属于公司账号，请使用添加内部成员流程",
                HttpStatus.CONFLICT
            );
        }
        if (!"COLLAB_EXTERNAL".equals(account.accountType())
            || !"ACTIVE".equals(account.status())
            || !passwordEncoder.matches(rawPassword, account.passwordHash())) {
            throw invitationUnavailable();
        }
        return account.id();
    }

    private Long createExternalAccount(
        String normalizedPhone,
        String phoneHash,
        String rawPassword,
        String displayName,
        Long createdBy
    ) {
        if (rawPassword.length() < 8 || rawPassword.length() > 72) {
            throw new BusinessException(
                "COLLAB_WEB_INVITATION_PASSWORD_INVALID",
                "密码长度需为 8 至 72 个字符",
                HttpStatus.BAD_REQUEST
            );
        }
        try {
            return accounts.createExternalAccount(new WebInvitationAccountGateway.NewExternalAccount(
                stableExternalUsername(phoneHash),
                normalizedPhone,
                passwordEncoder.encode(rawPassword),
                displayName,
                createdBy
            ));
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(
                "COLLAB_WEB_INVITATION_ACCOUNT_CONFLICT",
                "账号激活发生冲突，请重新打开邀请后再试",
                HttpStatus.CONFLICT
            );
        }
    }

    private static String stableExternalUsername(String phoneHash) {
        return "collab_ext_" + phoneHash.substring(0, 52);
    }

    private static String maskPhone(String normalizedPhone) {
        String digits = normalizedPhone.startsWith("+86") && normalizedPhone.length() == 14
            ? normalizedPhone.substring(3)
            : normalizedPhone.substring(1);
        if (digits.length() < 7) {
            return "****";
        }
        return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
    }

    private void requireActiveProjectOwner(Long projectId, Long actorUserId) {
        if (!invitations.isActiveProjectOwner(projectId, actorUserId)) {
            throw new BusinessException(
                "COLLAB_WEB_INVITATION_OWNER_REQUIRED",
                "只有当前项目负责人可以管理外部邀请",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private static boolean isTokenShapeValid(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{43}");
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.US_ASCII),
            right.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private static BusinessException invitationUnavailable() {
        return new BusinessException(
            "COLLAB_WEB_INVITATION_UNAVAILABLE",
            "邀请无效或已失效",
            HttpStatus.GONE
        );
    }

    private static String requireText(String value, int maxLength, String message) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank() || normalized.length() > maxLength) {
            throw badRequest("COLLAB_WEB_INVITATION_INPUT_INVALID", message);
        }
        return normalized;
    }

    private static void requireId(Long value, String code, String message) {
        if (value == null || value <= 0) {
            throw badRequest(code, message);
        }
    }

    private static BusinessException badRequest(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }
}
