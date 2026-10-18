package com.zhuoyu.delivery.collaboration.webinvitation;

import java.time.Instant;

public final class WebInvitationDtos {

    private WebInvitationDtos() {
    }

    public record CreateRequest(
        String inviteeName,
        String phoneNumber,
        Long unitId,
        Long roleId
    ) {
    }

    public record CreatedResponse(
        Long invitationId,
        String activationId,
        Instant expiresAt
    ) {
    }

    public record PreviewResponse(
        Long projectId,
        String projectName,
        String inviteeName,
        String phoneMasked,
        String unitName,
        String roleName,
        Instant expiresAt
    ) {
    }

    public record ActivationRequest(
        String phoneNumber,
        String displayName,
        String password
    ) {
    }

    public record ActivationResponse(
        Long userId,
        Long projectId,
        String projectName,
        String accountType
    ) {
    }

    public record ManagementResponse(
        Long invitationId,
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
