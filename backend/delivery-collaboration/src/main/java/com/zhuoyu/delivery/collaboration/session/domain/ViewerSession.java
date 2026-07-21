package com.zhuoyu.delivery.collaboration.session.domain;

import java.time.Instant;

public record ViewerSession(
    Long id,
    Long workspaceSessionId,
    Long userId,
    Long projectId,
    Long memberId,
    Long memberAuthVersion,
    Long jobId,
    Long revisionId,
    String revisionChecksum,
    String lightweightName,
    TokenDigest cookieDigest,
    Instant expiresAt
) {

    public ViewerSession {
        validateRevisionBinding(revisionId, revisionChecksum);
    }

    public record New(
        TokenDigest handleDigest,
        TokenDigest cookieDigest,
        Long workspaceSessionId,
        Long userId,
        Long projectId,
        Long memberId,
        Long memberAuthVersion,
        Long jobId,
        Long revisionId,
        String revisionChecksum,
        String lightweightName,
        Instant expiresAt
    ) {
        public New {
            validateRevisionBinding(revisionId, revisionChecksum);
        }

        public New(
            TokenDigest handleDigest,
            TokenDigest cookieDigest,
            Long workspaceSessionId,
            Long userId,
            Long projectId,
            Long memberId,
            Long memberAuthVersion,
            Long jobId,
            String lightweightName,
            Instant expiresAt
        ) {
            this(
                handleDigest,
                cookieDigest,
                workspaceSessionId,
                userId,
                projectId,
                memberId,
                memberAuthVersion,
                jobId,
                null,
                null,
                lightweightName,
                expiresAt
            );
        }
    }

    private static void validateRevisionBinding(Long revisionId, String revisionChecksum) {
        boolean hasRevisionId = revisionId != null;
        boolean hasChecksum = revisionChecksum != null && !revisionChecksum.isBlank();
        if (hasRevisionId != hasChecksum || (hasRevisionId && revisionId <= 0)) {
            throw new IllegalArgumentException(
                "revisionId and revisionChecksum must be present together"
            );
        }
    }
}
