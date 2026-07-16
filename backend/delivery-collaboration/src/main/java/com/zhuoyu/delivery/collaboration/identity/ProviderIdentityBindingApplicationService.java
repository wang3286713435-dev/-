package com.zhuoyu.delivery.collaboration.identity;

import com.zhuoyu.delivery.collaboration.application.CollaborationTokenCodec;
import com.zhuoyu.delivery.collaboration.identity.repository.ProjectInvitationRepository;
import com.zhuoyu.delivery.collaboration.identity.repository.ProviderIdentityBindingRepository;
import com.zhuoyu.delivery.collaboration.identity.repository.ProviderIdentityBindingRepository.IdentityBinding;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.LinkedHashSet;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProviderIdentityBindingApplicationService {

    private final ProjectInvitationRepository invitations;
    private final ProviderIdentityBindingRepository bindings;
    private final UserAccountRepository users;
    private final ProjectAccessApplicationService projectAccess;
    private final CollaborationTokenCodec tokenCodec;
    private final ProviderSubjectHasher subjectHasher;
    private final PhoneNumberNormalizer phoneNormalizer;
    private final Clock clock;

    public ProviderIdentityBindingApplicationService(
        ProjectInvitationRepository invitations,
        ProviderIdentityBindingRepository bindings,
        UserAccountRepository users,
        ProjectAccessApplicationService projectAccess,
        CollaborationTokenCodec tokenCodec,
        ProviderSubjectHasher subjectHasher,
        PhoneNumberNormalizer phoneNormalizer,
        Clock clock
    ) {
        this.invitations = invitations;
        this.bindings = bindings;
        this.users = users;
        this.projectAccess = projectAccess;
        this.tokenCodec = tokenCodec;
        this.subjectHasher = subjectHasher;
        this.phoneNormalizer = phoneNormalizer;
        this.clock = clock;
    }

    @Transactional
    public VerifiedInvitation consumeInvitation(
        CollaborationIdentityProvider provider,
        String tenantKey,
        String providerSubject,
        String rawInvitationToken
    ) {
        if (isBlank(rawInvitationToken)) {
            throw invalidInvitation();
        }
        return consumeLockedInvitation(
            provider,
            tenantKey,
            providerSubject,
            tokenCodec.sha256(rawInvitationToken),
            null
        );
    }

    @Transactional
    public VerifiedInvitation consumeHashedInvitation(
        CollaborationIdentityProvider provider,
        String tenantKey,
        String providerSubject,
        String invitationTokenHash,
        String providerVerifiedPhone
    ) {
        if (invitationTokenHash == null || !invitationTokenHash.matches("[A-Za-z0-9_-]{43}")) {
            throw invalidInvitation();
        }
        return consumeLockedInvitation(
            provider,
            tenantKey,
            providerSubject,
            invitationTokenHash,
            providerVerifiedPhone
        );
    }

    @Transactional
    public Long resolveOrBindWeComIdentity(
        String tenantKey,
        String providerSubject,
        String providerVerifiedPhone,
        Long projectId
    ) {
        if (isBlank(tenantKey) || isBlank(providerSubject) || projectId == null) {
            throw bindingConflict();
        }
        Instant now = clock.instant();
        CollaborationIdentityProvider provider = CollaborationIdentityProvider.WECOM;
        String subjectHash = subjectHasher.hash(provider.name(), tenantKey, providerSubject);
        Optional<IdentityBinding> bySubject = bindings.find(provider, tenantKey, subjectHash);
        Long userId;
        if (bySubject.isPresent()) {
            IdentityBinding existing = bySubject.get();
            if (!"ACTIVE".equals(existing.status()) || !subjectHash.equals(existing.subjectHash())) {
                throw bindingConflict();
            }
            userId = existing.userId();
            bindings.touch(existing.id(), now);
        } else {
            if (isBlank(providerVerifiedPhone)) {
                throw new BusinessException(
                    "COLLABORATION_WECOM_PHONE_REQUIRED",
                    "企业微信未返回手机号，无法完成首次身份绑定",
                    HttpStatus.FORBIDDEN
                );
            }
            String normalizedProviderPhone = phoneNormalizer.normalizeCorePhone(providerVerifiedPhone);
            var matchedUser = findByEquivalentPhone(providerVerifiedPhone, normalizedProviderPhone)
                .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.status()))
                .orElseThrow(() -> new BusinessException(
                    "COLLABORATION_IDENTITY_USER_NOT_FOUND",
                    "企业微信手机号未匹配到在职员工账号",
                    HttpStatus.FORBIDDEN
                ));
            String normalizedCorePhone = phoneNormalizer.normalizeCorePhone(matchedUser.phoneNumber());
            if (!constantTimeEquals(phoneHash(normalizedProviderPhone), phoneHash(normalizedCorePhone))) {
                throw new BusinessException(
                    "COLLABORATION_IDENTITY_USER_NOT_FOUND",
                    "企业微信手机号未匹配到在职员工账号",
                    HttpStatus.FORBIDDEN
                );
            }
            userId = matchedUser.id();
            Optional<IdentityBinding> byUser = bindings.findByUser(provider, tenantKey, userId);
            assertBindingCompatible(byUser, userId, subjectHash);
            if (byUser.isEmpty()) {
                try {
                    bindings.insert(new ProviderIdentityBindingRepository.NewBinding(
                        provider,
                        tenantKey,
                        subjectHash,
                        userId,
                        "PHONE_MATCH",
                        now,
                        userId
                    ));
                } catch (DuplicateKeyException exception) {
                    throw bindingConflict();
                }
            }
        }
        users.findById(userId)
            .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.status()))
            .orElseThrow(() -> new BusinessException(
                "COLLABORATION_USER_INACTIVE",
                "协同用户不存在或已停用",
                HttpStatus.FORBIDDEN
            ));
        try {
            projectAccess.requireAccessibleProject(userId, projectId);
        } catch (BusinessException exception) {
            throw new BusinessException(
                "COLLABORATION_PROJECT_SCOPE_VIOLATION",
                "该企业微信用户无权进入目标项目",
                HttpStatus.FORBIDDEN
            );
        }
        return userId;
    }

    private VerifiedInvitation consumeLockedInvitation(
        CollaborationIdentityProvider provider,
        String tenantKey,
        String providerSubject,
        String invitationTokenHash,
        String providerVerifiedPhone
    ) {
        if (provider == null || isBlank(tenantKey) || isBlank(providerSubject)) {
            throw invalidInvitation();
        }
        Instant now = clock.instant();
        var invitation = invitations.findForUpdate(invitationTokenHash)
            .orElseThrow(this::invalidInvitation);
        if (!"ISSUED".equals(invitation.status())
            || !invitation.expiresAt().isAfter(now)
            || invitation.provider() != provider) {
            throw invalidInvitation();
        }
        var user = users.findById(invitation.targetUserId())
            .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.status()))
            .orElseThrow(() -> new BusinessException(
                "COLLABORATION_USER_INACTIVE",
                "受邀用户不存在或已停用",
                HttpStatus.FORBIDDEN
            ));
        String currentPhoneHash = phoneHash(phoneNormalizer.normalizeCorePhone(user.phoneNumber()));
        if (!constantTimeEquals(currentPhoneHash, invitation.phoneHash())) {
            throw new BusinessException(
                "COLLABORATION_INVITATION_PHONE_MISMATCH",
                "受邀账号手机号已变化，原邀请不能继续使用",
                HttpStatus.FORBIDDEN
            );
        }
        try {
            projectAccess.requireAccessibleProject(user.id(), invitation.projectId());
        } catch (BusinessException exception) {
            throw new BusinessException(
                "COLLABORATION_INVITEE_NOT_PROJECT_MEMBER",
                "受邀用户已不属于当前项目",
                HttpStatus.FORBIDDEN
            );
        }

        String subjectHash = subjectHasher.hash(provider.name(), tenantKey, providerSubject);
        Optional<IdentityBinding> bySubject = bindings.find(provider, tenantKey, subjectHash);
        Optional<IdentityBinding> byUser = bindings.findByUser(provider, tenantKey, invitation.targetUserId());
        if (isBlank(providerVerifiedPhone)) {
            if (provider == CollaborationIdentityProvider.WECHAT_MINIPROGRAM) {
                throw new BusinessException(
                    "COLLABORATION_WECHAT_PHONE_REJECTED",
                    "微信手机号验证未通过",
                    HttpStatus.UNAUTHORIZED
                );
            }
            if (bySubject.isEmpty() && byUser.isEmpty()) {
                throw new BusinessException(
                    "COLLABORATION_WECOM_PHONE_REQUIRED",
                    "企业微信未返回手机号，无法完成首次身份绑定",
                    HttpStatus.FORBIDDEN
                );
            }
        } else {
            String providerPhoneHash = phoneHash(phoneNormalizer.normalizeCorePhone(providerVerifiedPhone));
            if (!constantTimeEquals(providerPhoneHash, invitation.phoneHash())) {
                throw new BusinessException(
                    "COLLABORATION_INVITATION_PHONE_MISMATCH",
                    "腾讯验证手机号与邀请手机号不一致",
                    HttpStatus.FORBIDDEN
                );
            }
        }
        assertBindingCompatible(bySubject, invitation.targetUserId(), subjectHash);
        assertBindingCompatible(byUser, invitation.targetUserId(), subjectHash);
        if (bySubject.isEmpty() && byUser.isEmpty()) {
            try {
                bindings.insert(new ProviderIdentityBindingRepository.NewBinding(
                    provider,
                    tenantKey,
                    subjectHash,
                    invitation.targetUserId(),
                    "INVITATION",
                    now,
                    invitation.createdBy()
                ));
            } catch (DuplicateKeyException exception) {
                throw bindingConflict();
            }
        } else {
            bySubject.or(() -> byUser).ifPresent(binding -> bindings.touch(binding.id(), now));
        }
        if (!invitations.markConsumed(invitation.id(), subjectHash, now)) {
            throw invalidInvitation();
        }
        return new VerifiedInvitation(
            invitation.targetUserId(),
            invitation.projectId(),
            invitation.target(),
            invitation.jobId()
        );
    }

    private void assertBindingCompatible(Optional<IdentityBinding> binding, Long userId, String subjectHash) {
        binding.ifPresent(existing -> {
            if (!"ACTIVE".equals(existing.status())
                || !userId.equals(existing.userId())
                || !subjectHash.equals(existing.subjectHash())) {
                throw bindingConflict();
            }
        });
    }

    private BusinessException bindingConflict() {
        return new BusinessException(
            "COLLABORATION_IDENTITY_BINDING_CONFLICT",
            "该身份已绑定其他协同账号",
            HttpStatus.CONFLICT
        );
    }

    private BusinessException invalidInvitation() {
        return new BusinessException(
            "COLLABORATION_INVITATION_INVALID",
            "邀请无效、已过期或已使用",
            HttpStatus.UNAUTHORIZED
        );
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private Optional<UserAccount> findByEquivalentPhone(String original, String normalized) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        candidates.add(original.trim());
        candidates.add(normalized);
        if (normalized.matches("\\+861[0-9]{10}")) {
            String national = normalized.substring(3);
            candidates.add(national);
            candidates.add("86" + national);
        }
        for (String candidate : candidates) {
            Optional<UserAccount> matched = users.findByPhoneNumber(candidate);
            if (matched.isPresent()) {
                return matched;
            }
        }
        return Optional.empty();
    }

    private String phoneHash(String normalizedPhone) {
        return subjectHasher.hash("PHONE", "COLLABORATION_INVITATION", normalizedPhone);
    }

    private boolean constantTimeEquals(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        return MessageDigest.isEqual(
            first.getBytes(StandardCharsets.US_ASCII),
            second.getBytes(StandardCharsets.US_ASCII)
        );
    }

    public record VerifiedInvitation(
        Long userId,
        Long projectId,
        String target,
        Long jobId
    ) {
    }
}
