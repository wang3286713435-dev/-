package com.zhuoyu.delivery.collaboration.session.application;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import java.time.Instant;

public record WorkspaceAccessContext(
    Long workspaceSessionId,
    Long userId,
    Long projectId,
    Long memberId,
    ProjectMembership.MemberType memberType,
    long memberAuthVersion,
    Instant expiresAt
) {
}
