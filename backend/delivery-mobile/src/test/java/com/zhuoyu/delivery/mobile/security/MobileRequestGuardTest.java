package com.zhuoyu.delivery.mobile.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

class MobileRequestGuardTest {

    @Test
    void boundsTrackedStateAndExpiresIdleKeys() {
        MobileAbuseProtectionProperties properties = new MobileAbuseProtectionProperties();
        properties.setFailureThreshold(10);
        properties.setMaxRequests(10);
        properties.setMaxTrackedKeys(4);
        properties.setStateTtl(Duration.ofMinutes(5));
        properties.setLockDuration(Duration.ofMinutes(5));
        MutableClock clock = new MutableClock(Instant.parse("2026-07-20T05:00:00Z"));
        var guard = new MobileRequestGuard(
            properties,
            new MobileTokenCodec(),
            mock(AuditLogApplicationService.class),
            clock
        );

        for (int index = 0; index < 10; index++) {
            guard.execute(
                MobileRequestGuard.Operation.REGISTRATION_STATUS,
                "rate-" + index,
                "credential-" + index,
                null,
                () -> "ok"
            );
        }
        assertThat(guard.trackedStateCount()).isLessThanOrEqualTo(4);

        clock.advance(Duration.ofMinutes(6));
        guard.execute(
            MobileRequestGuard.Operation.REGISTRATION_STATUS,
            "fresh-rate",
            "fresh-credential",
            null,
            () -> "ok"
        );

        assertThat(guard.trackedStateCount()).isEqualTo(2);
    }

    @Test
    void stableSubjectsBehindOneProxyUseIndependentRateBuckets() {
        MobileAbuseProtectionProperties properties = new MobileAbuseProtectionProperties();
        properties.setFailureThreshold(10);
        properties.setMaxRequests(2);
        var guard = new MobileRequestGuard(
            properties,
            new MobileTokenCodec(),
            mock(AuditLogApplicationService.class),
            Clock.fixed(Instant.parse("2026-07-20T05:00:00Z"), ZoneOffset.UTC)
        );
        String deviceA = MobileRequestGuard.rateKey("10.0.0.5", "device-a");
        String deviceB = MobileRequestGuard.rateKey("10.0.0.5", "device-b");

        guard.execute(MobileRequestGuard.Operation.WECHAT_EXCHANGE, deviceA, "code-a1", null, () -> "ok");
        guard.execute(MobileRequestGuard.Operation.WECHAT_EXCHANGE, deviceA, "code-a2", null, () -> "ok");
        assertThat(guard.execute(
            MobileRequestGuard.Operation.WECHAT_EXCHANGE,
            deviceB,
            "code-b1",
            null,
            () -> "ok"
        )).isEqualTo("ok");
        assertThatThrownBy(() -> guard.execute(
            MobileRequestGuard.Operation.WECHAT_EXCHANGE,
            deviceA,
            "code-a3",
            null,
            () -> "unreachable"
        )).isInstanceOf(MobileRateLimitException.class);
    }

    @Test
    void rateLimitUsesClientKeyEvenWhenCredentialsKeepChanging() {
        MobileAbuseProtectionProperties properties = new MobileAbuseProtectionProperties();
        properties.setFailureThreshold(10);
        properties.setMaxRequests(2);
        var guard = new MobileRequestGuard(
            properties,
            new MobileTokenCodec(),
            mock(AuditLogApplicationService.class),
            Clock.fixed(Instant.parse("2026-07-20T05:00:00Z"), ZoneOffset.UTC)
        );

        guard.execute(MobileRequestGuard.Operation.WECHAT_EXCHANGE, "127.0.0.1", "code-1", null, () -> "ok");
        guard.execute(MobileRequestGuard.Operation.WECHAT_EXCHANGE, "127.0.0.1", "code-2", null, () -> "ok");

        assertThatThrownBy(() -> guard.execute(
            MobileRequestGuard.Operation.WECHAT_EXCHANGE,
            "127.0.0.1",
            "code-3",
            null,
            () -> "unreachable"
        )).isInstanceOf(MobileRateLimitException.class);
    }

    @Test
    void locksRepeatedFailuresAndNeverWritesRawCredentialsToAudit() {
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        MobileAbuseProtectionProperties properties = new MobileAbuseProtectionProperties();
        properties.setFailureThreshold(2);
        properties.setMaxRequests(10);
        properties.setWindow(Duration.ofMinutes(1));
        properties.setLockDuration(Duration.ofMinutes(10));
        var guard = new MobileRequestGuard(
            properties,
            new MobileTokenCodec(),
            audit,
            Clock.fixed(Instant.parse("2026-07-20T05:00:00Z"), ZoneOffset.UTC)
        );
        String raw = "raw-refresh-token";

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> guard.execute(
                MobileRequestGuard.Operation.REFRESH,
                raw,
                null,
                () -> { throw new BusinessException("INVALID", "invalid", HttpStatus.UNAUTHORIZED); }
            )).isInstanceOf(BusinessException.class);
        }
        assertThatThrownBy(() -> guard.execute(
            MobileRequestGuard.Operation.REFRESH,
            raw,
            null,
            () -> "unreachable"
        )).isInstanceOf(MobileRateLimitException.class)
            .satisfies(error -> assertThat(((MobileRateLimitException) error).retryAfterSeconds()).isPositive());
        ArgumentCaptor<String> targetCaptor = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detailsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(audit, org.mockito.Mockito.atLeastOnce()).record(
            eq(null), eq("mobile"), eq("mobile.security.refresh"),
            eq("MOBILE_AUTH_ATTEMPT"), targetCaptor.capture(), eq(null), detailsCaptor.capture()
        );
        assertThat(targetCaptor.getAllValues()).allMatch(target -> !target.contains(raw));
        assertThat(detailsCaptor.getAllValues()).allMatch(details -> !details.toString().contains(raw));
        org.mockito.Mockito.verifyNoMoreInteractions(audit);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
