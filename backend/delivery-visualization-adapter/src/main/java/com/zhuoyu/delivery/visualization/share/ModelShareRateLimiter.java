package com.zhuoyu.delivery.visualization.share;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class ModelShareRateLimiter {

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final Clock clock;

    public ModelShareRateLimiter() {
        this(Clock.systemUTC());
    }

    ModelShareRateLimiter(Clock clock) {
        this.clock = clock;
    }

    public void requireExchangeAllowed(String publicId, String remoteAddress) {
        requireAllowed("exchange", publicId, remoteAddress, 30);
    }

    public void requireAssetAllowed(String sessionToken, String remoteAddress) {
        requireAllowed("asset", ModelShareTargetResolver.sha256(sessionToken), remoteAddress, 300);
    }

    private void requireAllowed(String action, String identity, String remoteAddress, int limit) {
        long minute = clock.millis() / 60_000L;
        String key = action + ":" + identity + ":" + safeAddress(remoteAddress);
        Window window = windows.compute(key, (ignored, current) -> {
            if (current == null || current.minute != minute) {
                return new Window(minute, new AtomicInteger(1));
            }
            current.count.incrementAndGet();
            return current;
        });
        if (window.count.get() > limit) {
            throw new BusinessException(
                "MODEL_SHARE_RATE_LIMITED",
                "访问过于频繁，请稍后重试。",
                HttpStatus.TOO_MANY_REQUESTS
            );
        }
        if (windows.size() > 10_000) {
            windows.entrySet().removeIf(entry -> entry.getValue().minute < minute - 2);
        }
    }

    private String safeAddress(String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) {
            return "unknown";
        }
        return ModelShareTargetResolver.sha256(remoteAddress.trim()).substring(0, 16);
    }

    private record Window(long minute, AtomicInteger count) {
    }
}
