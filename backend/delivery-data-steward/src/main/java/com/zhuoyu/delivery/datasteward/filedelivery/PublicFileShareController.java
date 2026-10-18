package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicFileShareController {

    private static final String SHARE = "/api/public/file-shares/{shareToken}";

    private final FileShareApplicationService shares;

    public PublicFileShareController(FileShareApplicationService shares) {
        this.shares = shares;
    }

    @GetMapping(SHARE)
    public ResponseEntity<ApiResponse<FileDeliveryDtos.PublicShareSummary>> summary(
        @PathVariable String shareToken,
        HttpServletRequest request
    ) {
        return secure(shares.publicSummary(shareToken, fingerprint(request)));
    }

    @PostMapping(SHARE + "/access-sessions")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareAccessSession>> access(
        @PathVariable String shareToken,
        @RequestBody FileDeliveryDtos.ShareAccessRequest body,
        HttpServletRequest request
    ) {
        return secure(shares.access(
            shareToken, body == null ? null : body.extractCode(), fingerprint(request)
        ));
    }

    @PostMapping(SHARE + "/access-sessions/{accessSessionId}/download-sessions")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareDownloadSession>> download(
        @PathVariable String shareToken,
        @PathVariable String accessSessionId,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        HttpServletRequest request
    ) {
        return secure(shares.createDownload(
            shareToken, accessSessionId, fingerprint(request), idempotencyKey
        ));
    }

    @PostMapping(SHARE + "/download-sessions/{downloadSessionId}:record-success")
    public ResponseEntity<ApiResponse<FileDeliveryDtos.ShareDownloadReceipt>> recordSuccess(
        @PathVariable String shareToken,
        @PathVariable String downloadSessionId,
        @RequestBody FileDeliveryDtos.ShareDownloadReceiptRequest body,
        HttpServletRequest request
    ) {
        // Resolving the public token here keeps a revoked share closed before recording heat.
        shares.publicSummary(shareToken, fingerprint(request));
        return secure(shares.recordSuccessfulDownload(
            downloadSessionId,
            fingerprint(request),
            body == null ? 0L : body.successfulBytes()
        ));
    }

    private static String fingerprint(HttpServletRequest request) {
        String address = request == null ? "unknown" : request.getRemoteAddr();
        String userAgent = request == null ? "unknown" : request.getHeader(HttpHeaders.USER_AGENT);
        if (userAgent == null || userAgent.isBlank()) {
            userAgent = "unknown";
        }
        if (userAgent.length() > 512) {
            userAgent = userAgent.substring(0, 512);
        }
        return address + "|" + userAgent;
    }

    private static <T> ResponseEntity<ApiResponse<T>> secure(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header("Referrer-Policy", "no-referrer")
            .header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
            .header("X-Content-Type-Options", "nosniff")
            .body(ApiResponse.success(value));
    }
}
