package com.zhuoyu.delivery.collaboration.webinvitation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WebInvitationRepository {

    boolean isActiveProjectOwner(Long projectId, Long actorUserId);

    Optional<AssignableRole> findAssignableRole(Long projectId, Long roleId);

    boolean isAssignableUnit(Long projectId, Long unitId);

    Long insert(NewInvitation invitation);

    Optional<InvitationPreview> findPreviewByTokenHash(String tokenHash);

    Optional<ActivationInvitation> findForUpdate(String tokenHash);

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
        String roleCode,
        String status,
        Instant expiresAt,
        Long createdBy,
        boolean teamManagementAllowed,
        boolean restrictedDataScopePresent
    ) {
        ActivationInvitation(
            Long id,
            Long projectId,
            String projectName,
            String inviteeName,
            String phoneHash,
            Long unitId,
            Long roleId,
            String roleCode,
            String status,
            Instant expiresAt,
            Long createdBy,
            boolean teamManagementAllowed
        ) {
            this(
                id,
                projectId,
                projectName,
                inviteeName,
                phoneHash,
                unitId,
                roleId,
                roleCode,
                status,
                expiresAt,
                createdBy,
                teamManagementAllowed,
                false
            );
        }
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
