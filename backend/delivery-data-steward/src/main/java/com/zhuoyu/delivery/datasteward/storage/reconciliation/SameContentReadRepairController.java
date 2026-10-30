package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward/projects/{projectId}")
public class SameContentReadRepairController {

    private final SecurityPrincipalAccessor principals;
    private final SameContentReadRepairApplicationService service;

    public SameContentReadRepairController(SecurityPrincipalAccessor principals, SameContentReadRepairApplicationService service) {
        this.principals = principals;
        this.service = service;
    }

    @PostMapping("/file-read-repairs:preview")
    public ResponseEntity<ApiResponse<SameContentReadRepairApplicationService.PreviewResult>> preview(
        @PathVariable long projectId, @Valid @RequestBody SameContentReadRepairApplicationService.PreviewRequest request) {
        return noStore(service.preview(projectId, actorId(), request));
    }

    @PostMapping("/file-read-repairs:execute")
    public ResponseEntity<ApiResponse<SameContentReadRepairApplicationService.ExecutionResult>> execute(
        @PathVariable long projectId, @Valid @RequestBody SameContentReadRepairApplicationService.ExecuteRequest request) {
        return noStore(service.execute(projectId, actorId(), request));
    }

    @PostMapping("/file-read-repairs:rollback")
    public ResponseEntity<ApiResponse<SameContentReadRepairApplicationService.ExecutionResult>> rollback(
        @PathVariable long projectId, @Valid @RequestBody SameContentReadRepairApplicationService.RollbackRequest request) {
        return noStore(service.rollback(projectId, actorId(), request));
    }

    private long actorId() { return principals.requireCurrentPrincipal().userId(); }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(result));
    }
}
