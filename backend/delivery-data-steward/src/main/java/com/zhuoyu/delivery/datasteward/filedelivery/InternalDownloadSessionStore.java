package com.zhuoyu.delivery.datasteward.filedelivery;

import java.time.Instant;

interface InternalDownloadSessionStore {

    Reservation issue(IssueCommand command);

    record IssueCommand(
        long cacheEntryId,
        long projectId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String checksum,
        long userId,
        String sourceClient,
        String idempotencyKeyDigest,
        String sessionDigest,
        String signedUrlEnvelope,
        Instant expiresAt,
        Instant now
    ) {
    }

    record Reservation(
        long cacheEntryId,
        String sessionDigest,
        String signedUrlEnvelope,
        Instant expiresAt,
        boolean newlyIssued
    ) {
    }
}
