package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = CollaborationMessagingController.class)
public class CollaborationMessagingExceptionHandler {

    @ExceptionHandler(MessagingRateLimitException.class)
    public ResponseEntity<ApiResponse<Void>> handleRateLimit(MessagingRateLimitException exception) {
        return ResponseEntity.status(exception.getStatus())
            .header(HttpHeaders.RETRY_AFTER, Integer.toString(exception.getRetryAfterSeconds()))
            .body(ApiResponse.error(exception.getCode(), exception.getMessage()));
    }
}
