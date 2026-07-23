package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class MobileRateLimitException extends BusinessException {

    private final long retryAfterSeconds;

    public MobileRateLimitException(long retryAfterSeconds) {
        super("MOBILE_RATE_LIMITED", "请求过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
