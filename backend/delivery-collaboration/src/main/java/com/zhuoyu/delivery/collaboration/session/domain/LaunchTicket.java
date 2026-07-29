package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;
import java.util.Objects;

public record LaunchTicket(
    Long id,
    String webSessionId,
    Long userId,
    Long accountAuthVersion,
    Long projectId,
    String target,
    String audience,
    String targetPath,
    Long jobId,
    Instant expiresAt,
    Instant consumedAt
) {

    public static final String COLLAB_AUDIENCE = "COLLAB";

    public record New(
        TokenDigest tokenDigest,
        String webSessionId,
        Long userId,
        Long accountAuthVersion,
        Long projectId,
        String target,
        String audience,
        String targetPath,
        Long jobId,
        Instant expiresAt
    ) {
        public New {
            Objects.requireNonNull(tokenDigest, "launch token digest");
            if (webSessionId == null || webSessionId.isBlank()) {
                throw new IllegalArgumentException("launch web session id is required");
            }
            Objects.requireNonNull(userId, "launch user id");
            if (accountAuthVersion == null || accountAuthVersion <= 0) {
                throw new IllegalArgumentException("launch account auth version must be positive");
            }
            Objects.requireNonNull(projectId, "launch project id");
            if (audience == null || audience.isBlank()) {
                throw new IllegalArgumentException("launch audience is required");
            }
            Objects.requireNonNull(expiresAt, "launch expiry");
        }
    }
}
