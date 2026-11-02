package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectInitializationCurrent;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectInitializationBatch;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectInitializationBatchRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/data-steward/nas-initialization")
public class NasProjectIntakeController {
    private final SecurityPrincipalAccessor principals;
    private final NasProjectIntakeQueryService queries;

    public NasProjectIntakeController(SecurityPrincipalAccessor principals, NasProjectIntakeQueryService queries) {
        this.principals = principals;
        this.queries = queries;
    }

    @GetMapping("/projects/by-id/{projectId}/current")
    public ResponseEntity<ApiResponse<NasProjectInitializationCurrent>> current(@PathVariable long projectId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.success(queries.current(principals.requireCurrentPrincipal().userId(), projectId)));
    }

    @PostMapping("/projects:current")
    public ResponseEntity<ApiResponse<NasProjectInitializationBatch>> batch(@Valid @RequestBody NasProjectInitializationBatchRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.success(queries.batch(principals.requireCurrentPrincipal().userId(), request.projectIds())));
    }

    @ExceptionHandler({org.springframework.web.bind.MethodArgumentNotValidException.class,
        org.springframework.http.converter.HttpMessageNotReadableException.class,
        org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse<Void>> invalidRequest(Exception error) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error("NAS_INITIALIZATION_REQUEST_INVALID", "初始化请求参数无效，请刷新后重试"));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> failure(BusinessException error) {
        return ResponseEntity.status(error.getStatus()).cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.error(error.getCode(), error.getMessage()));
    }
}
