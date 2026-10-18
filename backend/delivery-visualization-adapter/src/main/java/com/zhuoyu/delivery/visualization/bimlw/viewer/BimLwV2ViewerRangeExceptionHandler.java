package com.zhuoyu.delivery.visualization.bimlw.viewer;

import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class BimLwV2ViewerRangeExceptionHandler {

    @ExceptionHandler(BimLwV2ViewerRangeException.class)
    public ResponseEntity<ApiResponse<Void>> handle(
        BimLwV2ViewerRangeException exception
    ) {
        return ResponseEntity.status(exception.getStatus())
            .header(HttpHeaders.CONTENT_RANGE, "bytes */" + exception.totalLength())
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.error(exception.getCode(), exception.getMessage()));
    }
}
