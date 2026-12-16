package com.zhuoyu.delivery.core.auth.repository;

import com.zhuoyu.delivery.core.auth.domain.WebSession;
import java.time.Instant;
import java.util.Optional;

public interface WebSessionStore {

    void create(WebSession session);

    Optional<WebSession> findActive(String sessionId);

    boolean claimIfActive(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        Instant now
    );

    default boolean extendIfActive(
        String sessionId,
        Long userId,
        Long accountAuthVersion,
        Instant newExpiresAt,
        Instant now
    ) {
        return false;
    }

    boolean rotateRefreshToken(
        String sessionId,
        String expectedRefreshTokenHash,
        String replacementRefreshTokenHash,
        Instant replacementExpiresAt,
        Instant now
    );

    boolean revokeCurrent(String sessionId, Long userId, Instant now, String reason);
}
