package com.zhuoyu.delivery.collaboration.webinvitation;

import java.util.Optional;

public interface WebInvitationAccountGateway {

    Optional<ExistingAccount> findByNormalizedPhone(String normalizedPhone);

    Optional<ExistingAccount> lockByIdAndNormalizedPhoneForActivation(
        Long userId,
        String normalizedPhone
    );

    Long createExternalAccount(NewExternalAccount account);

    void ensureProjectViewerAccess(Long userId, Long projectId, Long actorUserId);

    Long upsertExternalMember(Long projectId, Long userId, Long unitId, Long invitedBy);

    void replaceMemberRole(Long projectId, Long memberId, Long roleId, Long assignedBy);

    record ExistingAccount(
        Long id,
        String passwordHash,
        String status,
        String accountType
    ) {
    }

    record NewExternalAccount(
        String username,
        String phoneNumber,
        String passwordHash,
        String displayName,
        Long createdBy
    ) {
    }
}
