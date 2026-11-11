package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.workspace.ModelFileInventoryDtos.ModelFileInventoryPage;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class CollaborationModelFileInventoryController {
    private final CollaborationModelFileInventoryService service;
    public CollaborationModelFileInventoryController(CollaborationModelFileInventoryService service) { this.service = service; }

    @GetMapping("/api/collaboration/projects/{projectId}/model-files")
    public ResponseEntity<ApiResponse<ModelFileInventoryPage>> readModelFileInventory(@PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "50") int limit,
        @RequestParam(defaultValue = "") String query, @RequestParam(defaultValue = "") String format) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(service.read(projectId, token, cursor, limit, query, format)));
    }
}
