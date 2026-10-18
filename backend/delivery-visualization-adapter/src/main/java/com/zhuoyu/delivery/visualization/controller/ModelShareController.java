package com.zhuoyu.delivery.visualization.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectContextApplicationService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.visualization.share.ModelShareApplicationService;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.CreateShareRequest;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.CreateShareResponse;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.ShareStatusResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/visualization-adapter/projects/{projectId}")
public class ModelShareController {

    private final SecurityPrincipalAccessor principals;
    private final ProjectContextApplicationService projectContext;
    private final ModelShareApplicationService shares;

    public ModelShareController(
        SecurityPrincipalAccessor principals,
        ProjectContextApplicationService projectContext,
        ModelShareApplicationService shares
    ) {
        this.principals = principals;
        this.projectContext = projectContext;
        this.shares = shares;
    }

    @GetMapping({"/files/{fileId}/share-status", "/files/{fileId}/model-share-status"})
    public ApiResponse<ShareStatusResponse> status(
        @PathVariable Long projectId,
        @PathVariable Long fileId
    ) {
        var principal = principals.requireCurrentPrincipal();
        projectContext.requireCurrentProject(principal, projectId);
        return ApiResponse.success(shares.status(principal.userId(), projectId, fileId));
    }

    @PostMapping("/files/{fileId}/model-shares")
    public ApiResponse<CreateShareResponse> create(
        @PathVariable Long projectId,
        @PathVariable Long fileId,
        @Valid @RequestBody CreateShareRequest request
    ) {
        var principal = principals.requireCurrentPrincipal();
        projectContext.requireCurrentProject(principal, projectId);
        return ApiResponse.success(shares.createOrRotate(principal.userId(), projectId, fileId, request));
    }

    @DeleteMapping("/model-shares/{shareId}")
    public ApiResponse<Void> revoke(
        @PathVariable Long projectId,
        @PathVariable String shareId
    ) {
        var principal = principals.requireCurrentPrincipal();
        projectContext.requireCurrentProject(principal, projectId);
        shares.revoke(principal.userId(), projectId, shareId);
        return ApiResponse.success(null);
    }
}
