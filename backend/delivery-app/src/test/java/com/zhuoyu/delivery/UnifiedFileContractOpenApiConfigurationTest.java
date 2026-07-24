package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Schema;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UnifiedFileContractOpenApiConfigurationTest {

    @Test
    void publishes_shared_file_identity_actions_and_error_codes() {
        Components components = new Components();
        OpenAPI openApi = new OpenAPI().components(components);

        UnifiedFileContractOpenApiConfiguration.customize(openApi);

        assertThat(components.getSchemas().get("FileAction").getEnum()).containsExactly(
            "VIEW",
            "PREVIEW",
            "DOWNLOAD",
            "CREATE_DIR",
            "UPLOAD",
            "UPLOAD_VERSION",
            "COPY",
            "MOVE",
            "RENAME",
            "SWITCH_CURRENT",
            "TRASH",
            "RESTORE",
            "ZIP"
        );
        assertThat(components.getSchemas().get("UnifiedFileErrorCode").getEnum()).containsExactly(
            "FILE_RESOURCE_NOT_FOUND",
            "FILE_ACCESS_CONTEXT_INVALID",
            "FILE_ACTION_FORBIDDEN",
            "FILE_DIRECTORY_BINDING_MISSING",
            "FILE_TARGET_NAME_CONFLICT",
            "FILE_DIRECTORY_CYCLE",
            "FILE_REVISION_CONFLICT",
            "FILE_TASK_QUOTA_EXCEEDED",
            "FILE_SCAN_REJECTED",
            "FILE_RESOURCE_TRASHED",
            "FILE_REVISION_NOT_SWITCHABLE",
            "FILE_NOT_OBJECTIFIED",
            "FILE_OBJECT_REPAIR_REQUIRED",
            "FILE_ACCESS_TICKET_EXPIRED",
            "FILE_ACCESS_TARGET_CHANGED"
        );

        Map<String, Schema> properties = components.getSchemas()
            .get("UnifiedFileResourceIdentity")
            .getProperties();
        assertThat(properties.keySet()).containsExactlyInAnyOrder(
            "directoryId",
            "parentId",
            "fileId",
            "revisionId",
            "trashEntryId",
            "copyTaskId",
            "zipTaskId",
            "uploadSessionId"
        );
        assertThat(properties.values()).allMatch(schema -> "string".equals(schema.getType()));
        assertThat(properties.get("parentId").getNullable()).isTrue();

        Schema<?> access = components.getSchemas().get("UnifiedFileResourceAccess");
        assertThat(access.getRequired()).containsExactlyInAnyOrder(
            "projectId",
            "identity",
            "resourceType",
            "lifecycleState",
            "storageState",
            "allowedActions"
        );
        assertThat(((Schema<?>) access.getProperties().get("allowedActions")).getType()).isEqualTo("array");
        assertThat(components.getSchemas().get("FileSearchScope").getEnum()).containsExactly(
            "CURRENT_DIRECTORY",
            "DESCENDANTS",
            "PROJECT"
        );
        assertThat(components.getSchemas().get("FileDirectoryIdentityMode").getEnum()).containsExactly(
            "CANONICAL",
            "LEGACY_HYBRID"
        );
        Schema<?> browserPage = components.getSchemas().get("UnifiedFileBrowserPage");
        assertThat(browserPage.getRequired()).containsExactlyInAnyOrder(
            "projectId",
            "directoryId",
            "identityMode",
            "breadcrumbs",
            "items",
            "nextCursor",
            "hasMore",
            "total"
        );
        Schema<?> fileDetail = components.getSchemas().get("UnifiedFileDetail");
        assertThat(fileDetail.getRequired()).contains(
            "access",
            "name",
            "sizeBytes",
            "revisionNumber",
            "locationLabel",
            "previewState",
            "modelState"
        );
        assertThat(fileDetail.getProperties().keySet()).doesNotContain(
            "storageUri",
            "bucket",
            "objectKey",
            "nasPath",
            "checksum"
        );
        Schema<?> accessTicket = components.getSchemas().get("UnifiedFileAccessTicket");
        assertThat(accessTicket).isNotNull();
        assertThat(accessTicket.getRequired()).containsExactlyInAnyOrder(
            "projectId",
            "fileId",
            "revisionId",
            "action",
            "contentPath",
            "expiresAt",
            "rangeSupported"
        );
        assertThat(accessTicket.getProperties().keySet()).doesNotContain(
            "storageUri",
            "bucket",
            "objectKey",
            "nasPath",
            "checksum",
            "workspaceToken"
        );
        assertThat(List.of(components.getSchemas().keySet())).isNotEmpty();
    }

    @Test
    void freezes_mobile_file_access_operation_ids() {
        OpenAPI openApi = new OpenAPI()
            .components(new Components())
            .paths(new Paths()
                .addPathItem(
                    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets",
                    new PathItem().post(new Operation())
                )
                .addPathItem(
                    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets",
                    new PathItem().post(new Operation())
                )
                .addPathItem(
                    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets",
                    new PathItem().post(new Operation())
                )
                .addPathItem(
                    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets",
                    new PathItem().post(new Operation())
                )
                .addPathItem(
                    "/api/mobile/v1/file-content/{ticket}",
                    new PathItem().get(new Operation())
                ));

        UnifiedFileContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getPaths()
            .get("/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets")
            .getPost()
            .getOperationId()).isEqualTo("createMobileCurrentFilePreviewTicket");
        assertThat(openApi.getPaths()
            .get("/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets")
            .getPost()
            .getOperationId()).isEqualTo("createMobileCurrentFileDownloadTicket");
        assertThat(openApi.getPaths()
            .get("/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets")
            .getPost()
            .getOperationId()).isEqualTo("createMobileRevisionFilePreviewTicket");
        assertThat(openApi.getPaths()
            .get("/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets")
            .getPost()
            .getOperationId()).isEqualTo("createMobileRevisionFileDownloadTicket");
        assertThat(openApi.getPaths()
            .get("/api/mobile/v1/file-content/{ticket}")
            .getGet()
            .getOperationId()).isEqualTo("readMobileFileAccessTicketContent");
    }
}
