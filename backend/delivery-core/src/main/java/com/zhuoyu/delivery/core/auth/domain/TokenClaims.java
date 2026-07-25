package com.zhuoyu.delivery.core.auth.domain;

public record TokenClaims(
    Long userId,
    String username,
    Long currentProjectId,
    Long authVersion,
    String tokenType
) {
    public TokenClaims(Long userId, String username, Long currentProjectId, String tokenType) {
        this(userId, username, currentProjectId, 1L, tokenType);
    }
}
