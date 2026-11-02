package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectDiscovery;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectPreflight;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationVersionRequest;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationResumeRequest;
import com.zhuoyu.delivery.shared.contract.nas.NasRootRebindRequest;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRoot;
import jakarta.validation.Valid;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.MissingRequestHeaderException;

@RestController
@RequestMapping("/api/data-steward/nas-initialization")
public class NasInitializationController {
    private final SecurityPrincipalAccessor principals;
    private final NasRootAdmissionService admission;
    private final NasInitializationApplicationService initialization;

    public NasInitializationController(SecurityPrincipalAccessor principals, NasRootAdmissionService admission,
                                       NasInitializationApplicationService initialization) {
        this.principals = principals;
        this.admission = admission;
        this.initialization = initialization;
    }

    @PostMapping("/discoveries")
    public ResponseEntity<ApiResponse<NasProjectDiscovery>> discover() {
        return response(admission.discover(actor()));
    }

    @PostMapping("/candidates/{candidateHandle}:preflight")
    public ResponseEntity<ApiResponse<NasProjectPreflight>> preflight(@PathVariable String candidateHandle) {
        return response(admission.preflight(actor(), candidateHandle));
    }

    @PostMapping("/candidates/{candidateHandle}:initialize")
    public ResponseEntity<ApiResponse<NasInitializationRun>> initialize(@PathVariable String candidateHandle,
        @RequestHeader("Idempotency-Key") String idempotencyKey, @Valid @RequestBody NasInitializationStartRequest request) {
        return response(admission.initialize(actor(), candidateHandle, idempotencyKey, request));
    }

    @PostMapping("/candidates/{candidateHandle}:rebind")
    public ResponseEntity<ApiResponse<NasInitializationRoot>> rebind(@PathVariable String candidateHandle,
        @Valid @RequestBody NasRootRebindRequest request) {
        return response(admission.rebind(actor(), candidateHandle, request.expectedCandidateRowVersion(), request.projectHandle(), request.expectedRootRowVersion()));
    }

    @GetMapping("/projects/{projectHandle}/runs/{runHandle}")
    public ResponseEntity<ApiResponse<NasInitializationRun>> progress(@PathVariable String projectHandle, @PathVariable String runHandle) {
        return response(initialization.get(actor(), projectHandle, runHandle));
    }

    @GetMapping("/projects/{projectHandle}/runs")
    public ResponseEntity<ApiResponse<com.zhuoyu.delivery.shared.contract.nas.NasInitializationRunPage>> history(@PathVariable String projectHandle,
        @org.springframework.web.bind.annotation.RequestParam(required = false) Long beforeGeneration,
        @org.springframework.web.bind.annotation.RequestParam(defaultValue = "20") int limit) {
        return response(initialization.history(actor(), projectHandle, beforeGeneration, limit));
    }

    @PostMapping("/projects/{projectHandle}/runs/{runHandle}:cancel")
    public ResponseEntity<ApiResponse<NasInitializationRun>> cancel(@PathVariable String projectHandle, @PathVariable String runHandle,
        @Valid @RequestBody NasInitializationVersionRequest request) {
        return response(initialization.cancel(actor(), projectHandle, runHandle, request.expectedRowVersion()));
    }

    @PostMapping("/projects/{projectHandle}/runs/{runHandle}:pause")
    public ResponseEntity<ApiResponse<NasInitializationRun>> pause(@PathVariable String projectHandle, @PathVariable String runHandle,
        @Valid @RequestBody NasInitializationVersionRequest request) {
        return response(initialization.pause(actor(), projectHandle, runHandle, request.expectedRowVersion()));
    }

    @PostMapping("/projects/{projectHandle}/runs/{runHandle}:resume")
    public ResponseEntity<ApiResponse<NasInitializationRun>> resume(@PathVariable String projectHandle, @PathVariable String runHandle,
        @Valid @RequestBody NasInitializationResumeRequest request) {
        return response(admission.resume(actor(), projectHandle, runHandle, request));
    }

    @PostMapping("/projects/{projectHandle}/runs/{runHandle}:retry-failed")
    public ResponseEntity<ApiResponse<NasInitializationRun>> retryFailed(@PathVariable String projectHandle, @PathVariable String runHandle,
        @Valid @RequestBody NasInitializationVersionRequest request) {
        return response(admission.retryFailed(actor(), projectHandle, runHandle, request.expectedRowVersion()));
    }

    private long actor() { return principals.requireCurrentPrincipal().userId(); }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> businessError(BusinessException error) {
        return ResponseEntity.status(error.getStatus()).cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class, MissingRequestHeaderException.class,
        org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse<Void>> invalidRequest(Exception error) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error("NAS_INITIALIZATION_REQUEST_INVALID", "初始化请求参数无效，请刷新后重试"));
    }

    private static <T> ResponseEntity<ApiResponse<T>> response(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(ApiResponse.success(result));
    }
}
