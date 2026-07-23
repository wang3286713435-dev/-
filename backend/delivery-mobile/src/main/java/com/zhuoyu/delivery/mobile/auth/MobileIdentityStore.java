package com.zhuoyu.delivery.mobile.auth;

import java.time.Instant;
import java.util.Optional;

public interface MobileIdentityStore {

    Optional<BoundEmployee> findBySubject(String tenantKey, String subjectHash);

    Optional<BoundEmployee> findByEquivalentPhone(String normalizedPhone);

    Optional<UserBinding> findByUser(String tenantKey, Long userId);

    void bind(String tenantKey, String subjectHash, Long userId);

    void markPhoneVerified(Long userId);

    void touch(Long bindingId, Instant lastSeenAt);

    record BoundEmployee(
        Long bindingId,
        Long userId,
        String username,
        String status,
        String accountType,
        String phoneNumber
    ) {
    }

    record UserBinding(Long bindingId, String subjectHash, String status) {
    }
}
