package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class MobileRateLimitExceptionHandler {

    @ExceptionHandler(MobileRateLimitException.class)
    public ResponseEntity<ApiResponse<Void>> handle(MobileRateLimitException exception) {
        return ResponseEntity.status(exception.getStatus())
            .header(HttpHeaders.RETRY_AFTER, String.valueOf(exception.retryAfterSeconds()))
            .body(ApiResponse.error(exception.getCode(), exception.getMessage()));
    }
}
