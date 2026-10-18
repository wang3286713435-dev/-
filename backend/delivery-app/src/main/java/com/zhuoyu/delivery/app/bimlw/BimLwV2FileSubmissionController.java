package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectContextApplicationService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(
    name = "delivery.bim-lw.submission.enabled",
    havingValue = "true"
)
public class BimLwV2FileSubmissionController {

    private final SecurityPrincipalAccessor principals;
    private final ProjectContextApplicationService projectContext;
    private final BimLwV2FileSubmissionService submissions;

    public BimLwV2FileSubmissionController(
        SecurityPrincipalAccessor principals,
        ProjectContextApplicationService projectContext,
        BimLwV2FileSubmissionService submissions
    ) {
        this.principals = principals;
        this.projectContext = projectContext;
        this.submissions = submissions;
    }

    @PostMapping("/api/visualization-adapter/projects/{projectId}/files/{fileId}/bim-lw-v2-jobs")
    public ResponseEntity<ApiResponse<BimLwV2FileSubmissionService.SubmissionResult>> submit(
        @PathVariable Long projectId,
        @PathVariable Long fileId
    ) {
        var principal = principals.requireCurrentCompanyPrincipal();
        projectContext.requireCurrentProject(principal, projectId);
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(submissions.submit(principal.userId(), projectId, fileId)));
    }
}
