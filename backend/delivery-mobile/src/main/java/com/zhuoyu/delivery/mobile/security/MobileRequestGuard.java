package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

@Component
public class MobileRequestGuard {

    private final MobileAbuseProtectionProperties properties;
    private final MobileTokenCodec tokenCodec;
    private final AuditLogApplicationService audit;
    private final Clock clock;
    private final LinkedHashMap<String, AttemptState> attempts = new LinkedHashMap<>(16, 0.75f, true);
    private final Object attemptRegistryLock = new Object();

    public MobileRequestGuard(
        MobileAbuseProtectionProperties properties,
        MobileTokenCodec tokenCodec,
        AuditLogApplicationService audit,
        Clock clock
    ) {
        this.properties = properties;
        this.tokenCodec = tokenCodec;
        this.audit = audit;
        this.clock = clock;
    }

    public <T> T execute(Operation operation, String rawKey, Long operatorId, Supplier<T> action) {
        return execute(operation, rawKey, rawKey, operatorId, action);
    }

    public <T> T execute(
        Operation operation,
        String rateKey,
        String failureKey,
        Long operatorId,
        Supplier<T> action
    ) {
        String rateDigest = tokenCodec.digest("RATE:" + operation.name() + ":" + normalizeKey(rateKey));
        String failureDigest = tokenCodec.digest("FAILURE:" + operation.name() + ":" + normalizeKey(failureKey));
        Instant now = clock.instant();
        AttemptState rateState;
        AttemptState failureState;
        synchronized (attemptRegistryLock) {
            pruneExpiredStates(now);
            rateState = acquireState(rateDigest, now);
            failureState = acquireState(failureDigest, now);
        }
        try {
            beforeAttempt(rateState, failureState, now);
        } catch (MobileRateLimitException exception) {
            audit(operation, failureDigest, operatorId, "RATE_LIMITED", exception.getCode());
            throw exception;
        }
        try {
            T result = action.get();
            synchronized (failureState) {
                failureState.failures = 0;
                failureState.lockedUntil = null;
            }
            audit(operation, failureDigest, operatorId, "SUCCESS", null);
            return result;
        } catch (BusinessException exception) {
            if (exception.getStatus().is4xxClientError()) {
                recordFailure(failureState, now);
            }
            audit(operation, failureDigest, operatorId, "FAILURE", exception.getCode());
            throw exception;
        }
    }

    public static String rateKey(String remoteAddress, String stableSubject) {
        return normalizeKey(remoteAddress) + "|" + normalizeKey(stableSubject);
    }

    int trackedStateCount() {
        synchronized (attemptRegistryLock) {
            return attempts.size();
        }
    }

    private AttemptState acquireState(String digest, Instant now) {
        AttemptState existing = attempts.get(digest);
        if (existing != null) {
            existing.lastTouchedAt = now;
            return existing;
        }
        int capacity = Math.max(2, properties.getMaxTrackedKeys());
        while (attempts.size() >= capacity) {
            Iterator<String> oldestKeys = attempts.keySet().iterator();
            if (!oldestKeys.hasNext()) {
                break;
            }
            oldestKeys.next();
            oldestKeys.remove();
        }
        AttemptState created = new AttemptState(now);
        attempts.put(digest, created);
        return created;
    }

    private void pruneExpiredStates(Instant now) {
        Duration retention = maximum(
            safeDuration(properties.getStateTtl(), Duration.ofMinutes(30)),
            safeDuration(properties.getWindow(), Duration.ofMinutes(1)),
            safeDuration(properties.getLockDuration(), Duration.ofMinutes(15))
        );
        Instant cutoff = now.minus(retention);
        Iterator<Map.Entry<String, AttemptState>> entries = attempts.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<String, AttemptState> entry = entries.next();
            if (entry.getValue().lastTouchedAt.isAfter(cutoff)) {
                break;
            }
            entries.remove();
        }
    }

    private Duration maximum(Duration first, Duration second, Duration third) {
        Duration maximum = first.compareTo(second) >= 0 ? first : second;
        return maximum.compareTo(third) >= 0 ? maximum : third;
    }

    private void beforeAttempt(AttemptState rateState, AttemptState failureState, Instant now) {
        synchronized (failureState) {
            if (failureState.lockedUntil != null && failureState.lockedUntil.isAfter(now)) {
                throw new MobileRateLimitException(secondsBetween(now, failureState.lockedUntil));
            }
        }
        synchronized (rateState) {
            Duration window = safeDuration(properties.getWindow(), Duration.ofMinutes(1));
            if (!rateState.windowStarted.plus(window).isAfter(now)) {
                rateState.windowStarted = now;
                rateState.requestCount = 0;
            }
            int maxRequests = Math.max(1, properties.getMaxRequests());
            if (rateState.requestCount >= maxRequests) {
                throw new MobileRateLimitException(secondsBetween(now, rateState.windowStarted.plus(window)));
            }
            rateState.requestCount++;
        }
    }

    private void recordFailure(AttemptState state, Instant now) {
        synchronized (state) {
            state.failures++;
            if (state.failures >= Math.max(1, properties.getFailureThreshold())) {
                state.lockedUntil = now.plus(safeDuration(properties.getLockDuration(), Duration.ofMinutes(15)));
            }
        }
    }

    private void audit(Operation operation, String digest, Long operatorId, String outcome, String failureCode) {
        Map<String, Object> details = failureCode == null
            ? Map.of("outcome", outcome)
            : Map.of("outcome", outcome, "failureCode", failureCode);
        audit.record(
            null,
            "mobile",
            "mobile.security." + operation.name().toLowerCase(),
            "MOBILE_AUTH_ATTEMPT",
            digest.substring(0, Math.min(16, digest.length())),
            operatorId,
            details
        );
    }

    private static String normalizeKey(String rawKey) {
        return rawKey == null || rawKey.isBlank() ? "anonymous" : rawKey.trim();
    }

    private Duration safeDuration(Duration configured, Duration fallback) {
        return configured == null || configured.isNegative() || configured.isZero() ? fallback : configured;
    }

    private long secondsBetween(Instant from, Instant to) {
        return Math.max(1, Duration.between(from, to).toSeconds());
    }

    public enum Operation {
        WECHAT_EXCHANGE,
        DEVELOPMENT_PASSWORD_LOGIN,
        REFRESH,
        REGISTRATION,
        REGISTRATION_STATUS,
        PHONE_VERIFY
    }

    private static final class AttemptState {
        private Instant windowStarted;
        private int requestCount;
        private int failures;
        private Instant lockedUntil;
        private Instant lastTouchedAt;

        private AttemptState(Instant windowStarted) {
            this.windowStarted = windowStarted;
            this.lastTouchedAt = windowStarted;
        }
    }
}
