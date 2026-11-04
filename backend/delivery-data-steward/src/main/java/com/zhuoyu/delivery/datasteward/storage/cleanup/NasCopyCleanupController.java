package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(prefix = "delivery.storage.nas-copy-cleanup", name = "enabled", havingValue = "true")
@RequestMapping("/api/data-steward/storage-copy-cleanup")
public class NasCopyCleanupController {
    private final SecurityPrincipalAccessor principals;
    private final NasCopyCleanupApplicationService service;

    public NasCopyCleanupController(SecurityPrincipalAccessor principals, NasCopyCleanupApplicationService service) {
        this.principals = principals;
        this.service = service;
    }

    @PostMapping("/plans")
    public ResponseEntity<ApiResponse<NasCopyCleanupApplicationService.PlanResult>> prepareNasCopyCleanupPlan(
        @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody NasCopyCleanupDtos.PlanRequest request) {
        return noStore(service.prepare(actor(), request, key));
    }

    @GetMapping("/plans/{planHandle}")
    public ResponseEntity<ApiResponse<NasCopyCleanupApplicationService.PlanResult>> getNasCopyCleanupPlan(
        @PathVariable String planHandle, @RequestParam(required = false) Long afterSequence,
        @RequestParam(defaultValue = "50") int limit) {
        return noStore(service.get(actor(), planHandle, afterSequence, limit));
    }

    @PostMapping("/plans/{planHandle}:execute")
    public ResponseEntity<ApiResponse<NasCopyCleanupApplicationService.CommandResult>> executeNasCopyCleanupPlan(
        @PathVariable String planHandle, @RequestHeader("Idempotency-Key") String key,
        @Valid @RequestBody NasCopyCleanupDtos.CommandRequest request) {
        return noStore(service.execute(actor(), planHandle, request, key));
    }

    @PostMapping("/plans/{planHandle}:pause")
    public ResponseEntity<ApiResponse<NasCopyCleanupApplicationService.CommandResult>> pauseNasCopyCleanupPlan(
        @PathVariable String planHandle, @RequestHeader("Idempotency-Key") String key,
        @Valid @RequestBody NasCopyCleanupDtos.PauseRequest request) {
        return noStore(service.pause(actor(), planHandle, request, key));
    }

    @PostMapping("/plans/{planHandle}:retry")
    public ResponseEntity<ApiResponse<NasCopyCleanupApplicationService.CommandResult>> retryNasCopyCleanupPlan(
        @PathVariable String planHandle, @RequestHeader("Idempotency-Key") String key,
        @Valid @RequestBody NasCopyCleanupDtos.CommandRequest request) {
        return noStore(service.retry(actor(), planHandle, request, key));
    }

    @ExceptionHandler({org.springframework.web.bind.MethodArgumentNotValidException.class,
        org.springframework.http.converter.HttpMessageNotReadableException.class,
        org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
        org.springframework.web.bind.MissingRequestHeaderException.class,
        org.springframework.web.bind.MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResponse<Void>> invalidRequest(Exception ignored) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error("NAS_COPY_REQUEST_INVALID", "副本清理请求参数无效，请核对后重试"));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> rejected(BusinessException error) {
        return ResponseEntity.status(error.getStatus()).cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> unavailable(Exception ignored) {
        return ResponseEntity.internalServerError().cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error("NAS_COPY_SERVICE_UNAVAILABLE", "副本清理服务暂时不可用，请保留原计划并稍后查询"));
    }

    private long actor() { return principals.requireCurrentPrincipal().userId(); }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(ApiResponse.success(value));
    }
}
