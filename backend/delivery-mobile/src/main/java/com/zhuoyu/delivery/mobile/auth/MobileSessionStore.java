package com.zhuoyu.delivery.mobile.auth;

import java.time.Instant;
import java.util.Optional;
import java.util.List;

public interface MobileSessionStore {

    void upsert(IssueSessionCommand command);

    Optional<UserSessionAccount> lockUserForSession(Long userId);

    Optional<RefreshBinding> findRefreshBinding(String refreshTokenHash);

    Optional<SessionRecord> findByRefreshHashForUpdate(String refreshTokenHash);

    void rotate(RotateSessionCommand command);

    Optional<AccessSessionRecord> findByAccessHash(String accessTokenHash, Instant now);

    boolean revokeOwnedDevice(Long userId, String deviceId, Instant now);

    List<DeviceSessionRecord> listActiveByUser(Long userId);

    boolean updateCurrentProject(Long sessionId, Long userId, Long projectId, Instant now);

    record IssueSessionCommand(
        Long userId,
        Long userAuthVersion,
        String deviceId,
        String deviceName,
        String platform,
        String systemInfo,
        String accessTokenHash,
        String refreshTokenHash,
        Instant accessExpiresAt,
        Instant refreshExpiresAt,
        Long currentProjectId,
        Instant now
    ) {
    }

    record UserSessionAccount(String status, String accountType, Long authVersion) {
    }

    record RefreshBinding(Long userId) {
    }

    record RotateSessionCommand(
        Long sessionId,
        String expectedRefreshTokenHash,
        String accessTokenHash,
        String refreshTokenHash,
        Instant accessExpiresAt,
        Instant refreshExpiresAt,
        Instant now
    ) {
    }

    record SessionRecord(
        Long id,
        Long userId,
        String deviceId,
        String deviceName,
        String platform,
        String systemInfo,
        Long currentProjectId,
        String status,
        String userStatus,
        Instant refreshExpiresAt,
        Instant lastSeenAt,
        Long sessionUserAuthVersion,
        Long currentUserAuthVersion
    ) {
        public SessionRecord(
            Long id,
            Long userId,
            String deviceId,
            String deviceName,
            String platform,
            String systemInfo,
            Long currentProjectId,
            String status,
            String userStatus,
            Instant refreshExpiresAt,
            Instant lastSeenAt
        ) {
            this(
                id,
                userId,
                deviceId,
                deviceName,
                platform,
                systemInfo,
                currentProjectId,
                status,
                userStatus,
                refreshExpiresAt,
                lastSeenAt,
                1L,
                1L
            );
        }
    }

    record AccessSessionRecord(
        Long id,
        Long userId,
        String username,
        String deviceId,
        Long currentProjectId,
        Instant accessExpiresAt,
        String userStatus,
        String accountType,
        Long userAuthVersion
    ) {
        public AccessSessionRecord(
            Long id,
            Long userId,
            String username,
            String deviceId,
            Long currentProjectId,
            Instant accessExpiresAt,
            String userStatus,
            String accountType
        ) {
            this(
                id,
                userId,
                username,
                deviceId,
                currentProjectId,
                accessExpiresAt,
                userStatus,
                accountType,
                1L
            );
        }
    }

    record DeviceSessionRecord(
        Long id,
        String deviceId,
        String deviceName,
        String platform,
        String systemInfo,
        Instant createdAt,
        Instant lastSeenAt
    ) {
    }
}
