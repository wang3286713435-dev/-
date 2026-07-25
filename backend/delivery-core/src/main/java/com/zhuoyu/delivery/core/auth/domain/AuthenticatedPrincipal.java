package com.zhuoyu.delivery.core.auth.domain;

public record AuthenticatedPrincipal(
    Long userId,
    String username,
    Long currentProjectId,
    Long authVersion
) {
    public AuthenticatedPrincipal(Long userId, String username, Long currentProjectId) {
        this(userId, username, currentProjectId, 1L);
    }
}
