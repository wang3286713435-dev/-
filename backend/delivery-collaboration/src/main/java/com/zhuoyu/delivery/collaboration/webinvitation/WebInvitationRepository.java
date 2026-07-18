package com.zhuoyu.delivery.collaboration.webinvitation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WebInvitationRepository {

    Optional<AssignableRole> findAssignableRoleForUpdate(Long projectId, Long roleId);

    boolean isAssignableUnitForUpdate(Long projectId, Long unitId);

    Long insert(NewInvitation invitation);

    Optional<InvitationPreview> findPreviewByTokenHash(String tokenHash);

    Optional<Long> findProjectIdByTokenHash(String tokenHash);

    boolean isActiveCoreProjectForUpdate(Long projectId);

    Optional<ActivationInvitation> findForUpdate(Long projectId, String tokenHash);

    Optional<InvitationState> findByProjectAndIdForUpdate(Long projectId, Long invitationId);

    boolean markActivated(Long projectId, Long invitationId, Long targetUserId, Instant activatedAt);

    boolean revoke(Long projectId, Long invitationId, Instant revokedAt);

    List<ManagementInvitation> findAllByProject(Long projectId);

    record AssignableRole(
        Long id,
        String code,
        String name,
        boolean teamManagementAllowed,
        boolean restrictedDataScopePresent
    ) {
        AssignableRole(Long id, String code, String name, boolean teamManagementAllowed) {
            this(id, code, name, teamManagementAllowed, false);
        }
    }

    record NewInvitation(
        String tokenHash,
        Long projectId,
        String inviteeName,
        String phoneHash,
        String phoneMasked,
        Long unitId,
        Long roleId,
        Instant expiresAt,
        Long createdBy
    ) {
    }

    record InvitationPreview(
        Long projectId,
        String projectName,
        String inviteeName,
        String phoneMasked,
        String unitName,
        String roleName,
        Instant expiresAt
    ) {
    }

    record ActivationInvitation(
        Long id,
        Long projectId,
        String projectName,
        String inviteeName,
        String phoneHash,
        Long unitId,
        Long roleId,
        String status,
        Instant expiresAt,
        Instant activatedAt,
        Instant revokedAt,
        Long createdBy
    ) {
    }

    record InvitationState(
        Long id,
        String status,
        Instant expiresAt,
        Instant activatedAt,
        Instant revokedAt
    ) {
    }

    record ManagementInvitation(
        Long id,
        String inviteeName,
        String phoneMasked,
        String unitName,
        String roleName,
        String status,
        Instant expiresAt,
        Instant activatedAt,
        Instant revokedAt,
        Instant createdAt
    ) {
    }
}
