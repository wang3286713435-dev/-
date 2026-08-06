package com.zhuoyu.delivery.collaboration.projectcontract;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryRoutes;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollaborationProjectContractQueryController {

    private final CollaborationProjectContractQueryService service;

    public CollaborationProjectContractQueryController(
        CollaborationProjectContractQueryService service
    ) {
        this.service = service;
    }

    @GetMapping(ProjectContractQueryRoutes.COLLABORATION)
    public ResponseEntity<ApiResponse<ProjectContractProfile>> get(
        @PathVariable Long projectId,
        @RequestHeader(
            name = CollaborationController.SESSION_HEADER,
            required = false
        ) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore().cachePrivate())
            .body(ApiResponse.success(service.get(projectId, workspaceToken)));
    }
}
