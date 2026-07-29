package com.zhuoyu.delivery.mobile.auth;

import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileDeviceDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.DeviceSessionDto;
import com.zhuoyu.delivery.mobile.api.DevicePlatform;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobileSessionService {

    private final MobileSessionStore store;
    private final MobileTokenCodec tokenCodec;
    private final MobileSessionProperties properties;
    private final Clock clock;

    public MobileSessionService(
        MobileSessionStore store,
        MobileTokenCodec tokenCodec,
        MobileSessionProperties properties,
        Clock clock
    ) {
        this.store = store;
        this.tokenCodec = tokenCodec;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public MobileSessionDto issue(Long userId, MobileDeviceDto device, Long currentProjectId) {
        var account = requireActiveCompanyAccount(userId);
        Instant now = clock.instant();
        Instant accessExpiresAt = now.plus(properties.getAccessTokenTtl());
        Instant refreshExpiresAt = now.plus(properties.getRefreshTokenTtl());
        String accessToken = tokenCodec.issue();
        String refreshToken = tokenCodec.issue();
        store.upsert(new MobileSessionStore.IssueSessionCommand(
            userId,
            account.authVersion(),
            device.deviceId(),
            trimToNull(device.deviceName()),
            device.platform().name(),
            trimToNull(device.system()),
            tokenCodec.digest(accessToken),
            tokenCodec.digest(refreshToken),
            accessExpiresAt,
            refreshExpiresAt,
            currentProjectId,
            now
        ));
        return new MobileSessionDto(
            "Bearer",
            accessToken,
            accessExpiresAt,
            refreshToken,
            refreshExpiresAt,
            device.deviceId(),
            userId,
            currentProjectId
        );
    }

    private MobileSessionStore.UserSessionAccount requireActiveCompanyAccount(Long userId) {
        var account = store.lockUserForSession(userId)
            .orElseThrow(() -> new BusinessException(
                "MOBILE_AUTH_ACCOUNT_DISABLED",
                "当前账号已停用",
                HttpStatus.FORBIDDEN
            ));
        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            throw new BusinessException(
                "MOBILE_AUTH_ACCOUNT_DISABLED",
                "当前账号已停用",
                HttpStatus.FORBIDDEN
            );
        }
        if (!"COMPANY".equals(account.accountType())) {
            throw new BusinessException(
                "MOBILE_AUTH_ACCOUNT_TYPE_FORBIDDEN",
                "非公司员工账号不能使用员工小程序",
                HttpStatus.FORBIDDEN
            );
        }
        return account;
    }

    @Transactional
    public MobileSessionDto refresh(String rawRefreshToken, String deviceId) {
        String refreshTokenHash;
        try {
            refreshTokenHash = tokenCodec.digest(rawRefreshToken);
        } catch (IllegalArgumentException exception) {
            throw invalidRefresh();
        }
        var binding = store.findRefreshBinding(refreshTokenHash)
            .orElseThrow(this::invalidRefresh);
        var account = store.lockUserForSession(binding.userId())
            .orElseThrow(this::invalidRefresh);
        var current = store.findByRefreshHashForUpdate(refreshTokenHash)
            .orElseThrow(this::invalidRefresh);
        Instant now = clock.instant();
        if (!current.userId().equals(binding.userId())
            || !"ACTIVE".equals(current.status())
            || !current.refreshExpiresAt().isAfter(now)) {
            throw invalidRefresh();
        }
        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            throw new BusinessException(
                "MOBILE_AUTH_ACCOUNT_DISABLED",
                "当前账号已停用",
                HttpStatus.FORBIDDEN
            );
        }
        if (!"COMPANY".equals(account.accountType())) {
            throw invalidRefresh();
        }
        if (!current.sessionUserAuthVersion().equals(account.authVersion())) {
            throw new BusinessException(
                "MOBILE_AUTH_SESSION_EXPIRED",
                "移动会话已失效，请重新登录",
                HttpStatus.UNAUTHORIZED
            );
        }
        if (deviceId == null || !current.deviceId().equals(deviceId.trim())) {
            throw new BusinessException(
                "MOBILE_AUTH_DEVICE_MISMATCH",
                "刷新令牌与当前设备不匹配",
                HttpStatus.UNAUTHORIZED
            );
        }
        String accessToken = tokenCodec.issue();
        String nextRefreshToken = tokenCodec.issue();
        Instant accessExpiresAt = now.plus(properties.getAccessTokenTtl());
        Instant refreshExpiresAt = now.plus(properties.getRefreshTokenTtl());
        store.rotate(new MobileSessionStore.RotateSessionCommand(
            current.id(),
            refreshTokenHash,
            tokenCodec.digest(accessToken),
            tokenCodec.digest(nextRefreshToken),
            accessExpiresAt,
            refreshExpiresAt,
            now
        ));
        return new MobileSessionDto(
            "Bearer",
            accessToken,
            accessExpiresAt,
            nextRefreshToken,
            refreshExpiresAt,
            current.deviceId(),
            current.userId(),
            current.currentProjectId()
        );
    }

    public List<DeviceSessionDto> listDevices(Long userId, Long currentSessionId) {
        return store.listActiveByUser(userId).stream()
            .map(device -> new DeviceSessionDto(
                device.deviceId(),
                device.deviceName(),
                DevicePlatform.valueOf(device.platform()),
                device.systemInfo(),
                device.id().equals(currentSessionId),
                device.createdAt(),
                device.lastSeenAt()
            ))
            .toList();
    }

    @Transactional
    public void revokeDevice(Long userId, String deviceId) {
        if (deviceId == null || deviceId.isBlank() || !store.revokeOwnedDevice(userId, deviceId.trim(), clock.instant())) {
            throw new BusinessException("MOBILE_DEVICE_NOT_FOUND", "设备会话不存在", HttpStatus.NOT_FOUND);
        }
    }

    @Transactional
    public void enterProject(Long sessionId, Long userId, Long projectId) {
        if (!store.updateCurrentProject(sessionId, userId, projectId, clock.instant())) {
            throw new BusinessException("MOBILE_SESSION_INVALID", "移动会话已失效", HttpStatus.UNAUTHORIZED);
        }
    }

    private BusinessException invalidRefresh() {
        return new BusinessException(
            "MOBILE_AUTH_INVALID_REFRESH",
            "refresh token 无效或已过期",
            HttpStatus.UNAUTHORIZED
        );
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
