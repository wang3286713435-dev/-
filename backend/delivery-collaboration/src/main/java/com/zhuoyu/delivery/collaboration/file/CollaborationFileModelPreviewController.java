package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.FileModelPreviewResult;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwDashboard;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyUpdateRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyView;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.PriorityUpdateResult;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(
    name = "delivery.bim-lw.viewer.enabled",
    havingValue = "true"
)
public class CollaborationFileModelPreviewController {

    private static final String FILE =
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}";

    private final CollaborationFileModelPreviewService service;

    public CollaborationFileModelPreviewController(
        CollaborationFileModelPreviewService service
    ) {
        this.service = service;
    }

    @PostMapping(FILE + ":open-model-preview")
    @Operation(operationId = "openCollaborationFileModelPreview")
    public ResponseEntity<ApiResponse<FileModelPreviewResult>> open(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestParam(name = "expectedSourceRevisionId", required = false) String expectedSourceRevisionId
    ) {
        return noStore(service.open(projectId, fileId, workspaceToken, expectedSourceRevisionId));
    }

    @GetMapping(FILE + "/model-preview-status")
    @Operation(operationId = "readCollaborationFileModelPreviewStatus")
    public ResponseEntity<ApiResponse<FileModelPreviewResult>> status(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestParam(name = "expectedSourceRevisionId", required = false) String expectedSourceRevisionId
    ) {
        return noStore(service.status(projectId, fileId, workspaceToken, expectedSourceRevisionId));
    }

    @PostMapping(FILE + ":retry-model-preview")
    @Operation(operationId = "retryCollaborationFileModelPreview")
    public ResponseEntity<ApiResponse<FileModelPreviewResult>> retry(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestParam(name = "expectedSourceRevisionId", required = false) String expectedSourceRevisionId,
        @RequestParam(name = "expectedJobId", required = false) String expectedJobId
    ) {
        return noStore(expectedJobId == null ? service.retry(projectId, fileId, workspaceToken, expectedSourceRevisionId)
            : service.retry(projectId, fileId, workspaceToken, expectedSourceRevisionId, expectedJobId));
    }

    @GetMapping("/api/collaboration/projects/{projectId}/bim-lw/dashboard")
    @Operation(operationId = "readCollaborationProjectBimLwDashboard")
    public ResponseEntity<ApiResponse<ProjectBimLwDashboard>> dashboard(
        @PathVariable Long projectId,
        @RequestParam(required = false) String cursor,
        @RequestParam(defaultValue = "50") int pageSize,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        return noStore(service.dashboard(
            projectId, cursor, pageSize, workspaceToken
        ));
    }

    @PostMapping(FILE + ":prioritize-model-preview")
    @Operation(operationId = "prioritizeCollaborationFileModelPreview")
    public ResponseEntity<ApiResponse<PriorityUpdateResult>> prioritize(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = "Idempotency-Key") String idempotencyKey,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken,
        @RequestParam(name = "expectedSourceRevisionId", required = false) String expectedSourceRevisionId
    ) {
        return noStore(service.prioritize(
            projectId, fileId, idempotencyKey, workspaceToken, expectedSourceRevisionId
        ));
    }

    @PatchMapping("/api/collaboration/projects/{projectId}/bim-lw/automation-policy")
    @Operation(operationId = "updateCollaborationProjectBimLwAutomationPolicy")
    public ResponseEntity<ApiResponse<AutomationPolicyView>> updatePolicy(
        @PathVariable Long projectId,
        @RequestBody AutomationPolicyUpdateRequest request,
        @RequestHeader(name = "Idempotency-Key") String idempotencyKey,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false)
        String workspaceToken
    ) {
        return noStore(service.updateProjectPolicy(
            projectId, request, idempotencyKey, workspaceToken
        ));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
