package com.zhuoyu.delivery.visualization.bimlw.preview;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PublicBimLwPreviewReviewStore {

    Optional<GuestAccountRecord> findGuestAccountByUsername(String username);

    void insertSession(ReviewSessionRecord session);

    Optional<ReviewSessionRecord> findActiveSession(String sessionTokenHash, Instant now);

    void deleteSession(String sessionTokenHash);

    void deleteExpiredSessions(Instant now);

    List<ViewpointRecord> listViewpoints(
        long shareId,
        String bindingDigest,
        boolean includeDeleted,
        int offset,
        int limit
    );

    Optional<ViewpointRecord> findViewpoint(long shareId, String id);

    Optional<ViewpointRecord> findViewpointByIdempotencyKey(
        long shareId,
        String createdByUsername,
        String idempotencyKey
    );

    long countActiveViewpoints(long shareId);

    void insertViewpoint(ViewpointRecord record);

    boolean softDeleteViewpoint(
        long shareId,
        String id,
        long expectedVersion,
        String updatedByUsername,
        Instant now
    );

    record GuestAccountRecord(
        long id,
        String username,
        String displayName,
        String passwordAlgorithm,
        String passwordSalt,
        String passwordHash,
        Integer pbkdf2Iterations,
        boolean enabled
    ) {
    }

    record ReviewSessionRecord(
        String sessionTokenHash,
        String accountSource,
        String accountRef,
        String username,
        String displayName,
        Instant expiresAt
    ) {
    }

    record ViewpointRecord(
        String id,
        long shareId,
        long projectId,
        String bindingDigest,
        String kind,
        String name,
        long version,
        String createdByUsername,
        String createdByDisplayName,
        String updatedByUsername,
        String bindingJson,
        String payloadJson,
        String idempotencyKey,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt
    ) {
    }
}
