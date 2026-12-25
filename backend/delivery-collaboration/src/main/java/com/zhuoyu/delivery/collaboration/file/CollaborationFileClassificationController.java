package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.BatchFileClassificationRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.BatchFileClassificationResult;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.ClassificationSnapshot;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.CreatePresetDisciplineDirectoriesRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.CreatePresetDisciplineDirectoriesResult;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.DirectoryClassificationItem;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.DisciplineOption;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.FileClassificationItem;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.UpdateDirectoryDisciplineRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.UpdateFileClassificationRequest;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(
    name = "delivery.collaboration.file-classification.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class CollaborationFileClassificationController {

    private static final String BASE = "/api/collaboration/projects/{projectId}/files-v2";
    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE_UPLOAD =
        new ProjectPermission("FILE", "UPLOAD", DataScope.PROJECT);
    private static final ProjectPermission FILE_CREATE_DIR =
        new ProjectPermission("FILE", "CREATE_DIR", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess;
    private final CollaborationFileClassificationGateway gateway;

    public CollaborationFileClassificationController(
        WorkspaceAccessService workspaceAccess,
        CollaborationFileClassificationGateway gateway
    ) {
        this.workspaceAccess = workspaceAccess;
        this.gateway = gateway;
    }

    @GetMapping(BASE + "/disciplines")
    public ResponseEntity<ApiResponse<List<DisciplineOption>>> listDisciplines(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        workspaceAccess.requireAccess(projectId, token, FILE_VIEW);
        return noStore(gateway.listDisciplines(projectId));
    }

    @GetMapping(BASE + "/classifications")
    public ResponseEntity<ApiResponse<ClassificationSnapshot>> readClassifications(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestParam(required = false) String fileIds,
        @RequestParam(required = false) String directoryIds
    ) {
        workspaceAccess.requireAccess(projectId, token, FILE_VIEW);
        return noStore(gateway.readClassifications(
            projectId,
            splitIds(fileIds),
            splitIds(directoryIds)
        ));
    }

    @GetMapping(BASE + "/classifications/filter")
    public ResponseEntity<ApiResponse<List<String>>> filterByDiscipline(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestParam String disciplineCode
    ) {
        workspaceAccess.requireAccess(projectId, token, FILE_VIEW);
        return noStore(gateway.filterFileIdsByDiscipline(projectId, disciplineCode));
    }

    @PatchMapping(BASE + "/files/{fileId}/classification")
    public ResponseEntity<ApiResponse<FileClassificationItem>> updateFileClassification(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UpdateFileClassificationRequest request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, FILE_UPLOAD);
        return noStore(gateway.updateFileClassification(
            context.userId(), projectId, fileId, request
        ));
    }

    @PostMapping(BASE + "/files:batch-classification")
    public ResponseEntity<ApiResponse<BatchFileClassificationResult>> batchUpdateFileClassification(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody BatchFileClassificationRequest request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, FILE_UPLOAD);
        return noStore(gateway.batchUpdateFileClassification(
            context.userId(), projectId, request
        ));
    }

    @PatchMapping(BASE + "/directories/{directoryId}/default-discipline")
    public ResponseEntity<ApiResponse<DirectoryClassificationItem>> updateDirectoryDefaultDiscipline(
        @PathVariable Long projectId,
        @PathVariable String directoryId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UpdateDirectoryDisciplineRequest request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, FILE_CREATE_DIR);
        return noStore(gateway.updateDirectoryDefaultDiscipline(
            context.userId(), projectId, directoryId, request
        ));
    }

    @PostMapping(BASE + "/directories:preset-disciplines")
    public ResponseEntity<ApiResponse<CreatePresetDisciplineDirectoriesResult>> createPresetDisciplineDirectories(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody CreatePresetDisciplineDirectoriesRequest request
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(projectId, token, FILE_CREATE_DIR);
        return noStore(gateway.createPresetDisciplineDirectories(
            context.userId(), projectId, request
        ));
    }

    private static List<String> splitIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .distinct()
            .limit(200)
            .toList();
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
