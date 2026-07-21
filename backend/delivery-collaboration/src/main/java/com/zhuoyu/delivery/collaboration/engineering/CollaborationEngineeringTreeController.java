package com.zhuoyu.delivery.collaboration.engineering;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnBean(EngineeringTreeGateway.class)
public class CollaborationEngineeringTreeController {

    private final CollaborationEngineeringTreeService service;

    public CollaborationEngineeringTreeController(CollaborationEngineeringTreeService service) {
        this.service = service;
    }

    @GetMapping("/api/collaboration/projects/{projectId}/engineering-tree")
    public ResponseEntity<ApiResponse<List<EngineeringTreeDtos.Node>>> getTree(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String workspaceToken
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.getTree(projectId, workspaceToken)));
    }
}
