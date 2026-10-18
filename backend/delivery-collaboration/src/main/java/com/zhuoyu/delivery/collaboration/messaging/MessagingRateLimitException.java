package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;

public class MessagingRateLimitException extends BusinessException {

    private final int retryAfterSeconds;

    public MessagingRateLimitException(int retryAfterSeconds) {
        super(
            "COLLAB_MESSAGE_RATE_LIMITED",
            "消息发送过于频繁，请稍后重试",
            HttpStatus.TOO_MANY_REQUESTS
        );
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public int getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
