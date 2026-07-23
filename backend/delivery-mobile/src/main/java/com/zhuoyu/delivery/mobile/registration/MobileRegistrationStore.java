package com.zhuoyu.delivery.mobile.registration;

import java.time.Instant;
import java.util.Optional;

public interface MobileRegistrationStore {

    Optional<IntentRecord> findIntentForUpdate(String tokenHash);

    void revokeIssuedIntents(String provider, String tenantKey, String subjectHash, Instant now);

    void insertIntent(NewIntent command);

    Long insert(NewRegistration command);

    void markIntentConsumed(Long intentId, Instant consumedAt);

    Optional<RegistrationRecord> findByIdentity(String provider, String tenantKey, String subjectHash);

    Optional<RegistrationRecord> findByStatusTokenHash(String statusTokenHash);

    record NewIntent(
        String tokenHash,
        String provider,
        String tenantKey,
        String subjectHash,
        String phoneNumber,
        Instant expiresAt,
        Instant now
    ) {
    }

    record IntentRecord(
        Long id,
        String provider,
        String tenantKey,
        String subjectHash,
        String phoneNumber,
        String status,
        Instant expiresAt
    ) {
    }

    record NewRegistration(
        String provider,
        String tenantKey,
        String subjectHash,
        String phoneNumber,
        String realName,
        String nickname,
        String departmentApplication,
        String passwordHash,
        String state,
        String statusTokenHash,
        Instant submittedAt
    ) {
    }

    record RegistrationRecord(
        Long id,
        String provider,
        String tenantKey,
        String subjectHash,
        String phoneNumber,
        String realName,
        String nickname,
        String departmentApplication,
        String state,
        String rejectionReason,
        Long approvedUserId,
        Instant submittedAt,
        Instant decidedAt
    ) {
    }
}
