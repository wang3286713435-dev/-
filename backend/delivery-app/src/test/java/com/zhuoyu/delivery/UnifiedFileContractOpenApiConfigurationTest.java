package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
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
            "SHARE",
            "ZIP"
        );
        assertThat(components.getSchemas().get("FileAvailabilityReason").getEnum())
            .containsExactly(
                "AVAILABLE", "SOURCE_MISSING_CONFIRMED", "NOT_OBJECTIFIED", "PROCESSING",
                "RECYCLED", "ACCESS_REVOKED", "UNSUPPORTED_PREVIEW"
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
            "FILE_ACCESS_TARGET_CHANGED",
            "FILE_CONCURRENT_MODIFICATION",
            "FILE_IDEMPOTENCY_CONFLICT",
            "FILE_UPLOAD_SESSION_NOT_FOUND",
            "FILE_UPLOAD_SESSION_STATE_INVALID",
            "FILE_UPLOAD_PART_INVALID",
            "FILE_UPLOAD_CONFLICT_DECISION_INVALID",
            "FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT",
            "FILE_TRASH_ENTRY_NOT_FOUND",
            "FILE_VERSION_UPLOAD_TARGET_CHANGED",
            "FILE_TASK_NOT_FOUND",
            "FILE_TASK_STATE_INVALID",
            "FILE_ZIP_SOURCE_INVALID",
            "FILE_ZIP_NOT_READY",
            "FILE_THUMBNAIL_NOT_READY",
            "FILE_THUMBNAIL_NOT_AVAILABLE",
            "FILE_THUMBNAIL_VERSION_CHANGED",
            "FILE_THUMBNAIL_TICKET_INVALID"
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
            "availabilityReason",
            "allowedActions",
            "rowVersion"
        );
        assertThat(access.getRequired()).doesNotContain("contentSafety");
        assertThat(components.getSchemas().get("UnifiedFileStorageState").getEnum()).containsExactly(
            "OBJECT_STORED",
            "NAS_ONLY",
            "NAS_READ_ONLY",
            "OBJECT_REPAIR_REQUIRED",
            "NOT_APPLICABLE"
        );
        assertThat(access.getProperties().get("storageState").get$ref())
            .isEqualTo("#/components/schemas/UnifiedFileStorageState");
        Schema<?> browserEntry = components.getSchemas().get("UnifiedFileBrowserEntry");
        assertThat(browserEntry.getProperties().get("bimPreviewReady").getType()).isEqualTo("boolean");
        assertThat(browserEntry.getProperties().get("bimPreviewReady").getNullable()).isTrue();
        assertThat(browserEntry.getRequired()).doesNotContain("bimPreviewReady");
        assertThat(access.getProperties().get("rowVersion").getFormat()).isEqualTo("int64");
        assertThat(access.getProperties().get("contentSafety").getAllOf()).isNotNull();
        assertThat(access.getProperties().get("contentSafety").getAllOf()).hasSize(1);
        assertThat(((Schema<?>)access.getProperties().get("contentSafety").getAllOf().getFirst()).get$ref())
            .isEqualTo("#/components/schemas/UnifiedFileContentSafety");
        assertThat(access.getProperties().get("contentSafety").getNullable()).isTrue();
        Schema<?> contentSafety=components.getSchemas().get("UnifiedFileContentSafety");
        assertThat(contentSafety.getProperties().get("integrityState").getEnum()).containsExactly("VERIFIED","UNKNOWN");
        assertThat(contentSafety.getProperties().get("scanState").getEnum()).containsExactly("SAFE","NOT_SCANNED","REJECTED","UNKNOWN");
        assertThat(contentSafety.getProperties().get("scannedAt").getNullable()).isTrue();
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
            "currentDirectoryAccess",
            "identityMode",
            "breadcrumbs",
            "items",
            "nextCursor",
            "hasMore",
            "total"
        );
        assertThat(browserPage.getProperties().get("currentDirectoryAccess").get$ref())
            .isEqualTo("#/components/schemas/UnifiedFileResourceAccess");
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
        assertThat(fileDetail.getRequired()).contains("thumbnail");
        Schema<?> thumbnailProperty = fileDetail.getProperties().get("thumbnail");
        assertThat(thumbnailProperty.getNullable()).isTrue();
        assertThat(thumbnailProperty.getAllOf()).singleElement()
            .extracting(Schema::get$ref)
            .isEqualTo("#/components/schemas/UnifiedFileThumbnail");
        Schema<?> thumbnail = components.getSchemas().get("UnifiedFileThumbnail");
        assertThat(thumbnail.getRequired()).containsExactlyInAnyOrder(
            "source", "revisionId", "contentType", "width", "height", "updatedAt"
        );
        assertThat(thumbnail.getProperties().keySet()).doesNotContain(
            "storageObjectId", "sourceObjectVersionId", "bucket", "objectKey", "checksum"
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
        Schema<?> thumbnailTicket = components.getSchemas().get("UnifiedFileThumbnailAccessTicket");
        assertThat(thumbnailTicket.getRequired()).containsExactlyInAnyOrder(
            "projectId", "fileId", "revisionId", "contentType", "contentPath", "expiresAt"
        );
        assertThat(thumbnailTicket.getProperties().keySet()).doesNotContain(
            "storageObjectId", "sourceObjectVersionId", "bucket", "objectKey", "checksum"
        );
        assertThat(List.of(components.getSchemas().keySet())).isNotEmpty();
        assertThat(components.getSchemas().keySet()).contains(
            "UnifiedFileCreateDirectoryRequest",
            "UnifiedFileRenameRequest",
            "UnifiedFileMoveRequest",
            "UnifiedFileCopyFileRequest",
            "UnifiedFileTrashRequest",
            "UnifiedFileRestoreRequest",
            "UnifiedFilePrepareUploadRequest",
            "UnifiedFileUploadSession",
            "UnifiedFileTrashPage",
            "UnifiedFileProjectChanges",
            "UnifiedFileFileVersionPage",
            "UnifiedFilePrepareVersionUploadRequest",
            "UnifiedFileSwitchCurrentVersionRequest",
            "UnifiedFileDirectoryCopyRequest",
            "UnifiedFileBatchCommandRequest",
            "UnifiedFileBatchCommandResult",
            "UnifiedFileZipPrepareRequest",
            "UnifiedFileCancelTaskRequest",
            "UnifiedFileFileTask",
            "UnifiedFileZipDownloadTicket"
        );
        assertThat(components.getSchemas().get("UnifiedFileFileTask").getProperties().keySet())
            .doesNotContain("storageUri", "bucket", "objectKey", "nasPath", "databaseId");
    }

    @Test
    void makes_the_runtime_browser_page_current_directory_access_required() {
        ObjectSchema generatedBrowserPage = new ObjectSchema();
        generatedBrowserPage.addProperty("projectId", new StringSchema());
        generatedBrowserPage.addProperty("currentDirectoryAccess", new ObjectSchema());
        generatedBrowserPage.setRequired(new java.util.ArrayList<>(List.of("projectId")));
        Components components = new Components()
            .addSchemas("BrowserPage", generatedBrowserPage);
        OpenAPI openApi = new OpenAPI().components(components);

        UnifiedFileContractOpenApiConfiguration.customize(openApi);

        Schema<?> browserPage = components.getSchemas().get("BrowserPage");
        assertThat(browserPage.getRequired()).contains("currentDirectoryAccess");
        assertThat(browserPage.getProperties().get("currentDirectoryAccess").get$ref())
            .isEqualTo("#/components/schemas/UnifiedFileResourceAccess");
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
                )
                .addPathItem(
                    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/thumbnail-tickets",
                    new PathItem().post(new Operation())
                )
                .addPathItem(
                    "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/thumbnail-content/{ticket}",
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
        assertThat(openApi.getPaths()
            .get("/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/thumbnail-tickets")
            .getPost()
            .getOperationId()).isEqualTo("createMobileCurrentFileThumbnailTicket");
        assertThat(openApi.getPaths()
            .get("/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/thumbnail-content/{ticket}")
            .getGet()
            .getOperationId()).isEqualTo("readMobileCurrentFileThumbnailContent");
    }

    @Test
    void freezes_collaboration_thumbnail_ticket_operation_ids() {
        String base = "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}";
        OpenAPI openApi = new OpenAPI().components(new Components()).paths(new Paths()
            .addPathItem(base + "/thumbnail-tickets", new PathItem().post(new Operation()))
            .addPathItem(
                base + "/thumbnail-content/{ticket}",
                new PathItem().get(new Operation())
            ));

        UnifiedFileContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getPaths().get(base + "/thumbnail-tickets")
            .getPost().getOperationId())
            .isEqualTo("createCollaborationCurrentFileThumbnailTicket");
        assertThat(openApi.getPaths().get(base + "/thumbnail-content/{ticket}")
            .getGet().getOperationId())
            .isEqualTo("readCollaborationCurrentFileThumbnailContent");
    }

    @Test
    void freezes_every_collaboration_file_manager_m1_operation_id() {
        String base = "/api/collaboration/projects/{projectId}/files-v2";
        OpenAPI openApi = new OpenAPI().components(new Components()).paths(new Paths()
            .addPathItem(base + "/directories", new PathItem().post(new Operation()))
            .addPathItem(base + "/directories/{directoryId}/name", new PathItem().patch(new Operation()))
            .addPathItem(base + "/directories/{directoryId}:move", new PathItem().post(new Operation()))
            .addPathItem(base + "/directories/{directoryId}:trash", new PathItem().post(new Operation()))
            .addPathItem(base + "/files/{fileId}/name", new PathItem().patch(new Operation()))
            .addPathItem(base + "/files/{fileId}:move", new PathItem().post(new Operation()))
            .addPathItem(base + "/files/{fileId}:copy", new PathItem().post(new Operation()))
            .addPathItem(base + "/files/{fileId}:trash", new PathItem().post(new Operation()))
            .addPathItem(base + "/trash", new PathItem().get(new Operation()))
            .addPathItem(base + "/trash/{trashEntryId}:restore", new PathItem().post(new Operation()))
            .addPathItem(base + "/uploads", new PathItem().post(new Operation()))
            .addPathItem(base + "/uploads/{sessionId}", new PathItem().get(new Operation()))
            .addPathItem(
                base + "/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}",
                new PathItem().put(new Operation())
            )
            .addPathItem(
                base + "/uploads/{sessionId}/entries/{entryOrdinal}:finalize",
                new PathItem().post(new Operation())
            )
            .addPathItem(
                base + "/uploads/{sessionId}/entries/{entryOrdinal}:conflict",
                new PathItem().post(new Operation())
            )
            .addPathItem(base + "/uploads/{sessionId}:{action}", new PathItem().post(new Operation()))
            .addPathItem(base + "/changes", new PathItem().get(new Operation()))
        );

        UnifiedFileContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getPaths().get(base + "/directories").getPost().getOperationId())
            .isEqualTo("createCollaborationDirectory");
        assertThat(openApi.getPaths().get(base + "/directories/{directoryId}/name").getPatch().getOperationId())
            .isEqualTo("renameCollaborationDirectory");
        assertThat(openApi.getPaths().get(base + "/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}")
            .getPut().getOperationId()).isEqualTo("storeCollaborationUploadPart");
        assertThat(openApi.getPaths().get(base + "/uploads/{sessionId}/entries/{entryOrdinal}:finalize")
            .getPost().getOperationId()).isEqualTo("finalizeCollaborationUploadEntry");
        assertThat(openApi.getPaths().get(base + "/uploads/{sessionId}/entries/{entryOrdinal}:conflict")
            .getPost().getOperationId()).isEqualTo("resolveCollaborationUploadConflict");
        assertThat(openApi.getPaths().get(base + "/uploads/{sessionId}:{action}").getPost().getOperationId())
            .isEqualTo("changeCollaborationUploadState");
        assertThat(openApi.getPaths().get(base + "/changes").getGet().getOperationId())
            .isEqualTo("readCollaborationProjectChanges");
    }

    @Test
    void freezes_every_collaboration_file_manager_m2_operation_id() {
        String base = "/api/collaboration/projects/{projectId}/files-v2";
        OpenAPI openApi = new OpenAPI().components(new Components()).paths(new Paths()
            .addPathItem(base + "/files/{fileId}/versions", new PathItem().get(new Operation()))
            .addPathItem(base + "/files/{fileId}/versions/uploads", new PathItem().post(new Operation()))
            .addPathItem(base + "/files/{fileId}/revisions/{revisionId}:switch-current", new PathItem().post(new Operation()))
            .addPathItem(base + "/directories/{directoryId}:copy", new PathItem().post(new Operation()))
            .addPathItem(base + "/batch", new PathItem().post(new Operation()))
            .addPathItem(base + "/zip-tasks", new PathItem().post(new Operation()))
            .addPathItem(base + "/tasks/{taskId}", new PathItem().get(new Operation()))
            .addPathItem(base + "/tasks/{taskId}:cancel", new PathItem().post(new Operation()))
            .addPathItem(base + "/zip-tasks/{taskId}/download-tickets", new PathItem().post(new Operation()))
            .addPathItem(base + "/zip-content/{ticket}", new PathItem().get(new Operation()))
        );

        UnifiedFileContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getPaths().get(base + "/files/{fileId}/versions").getGet().getOperationId())
            .isEqualTo("listCollaborationFileVersions");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/versions/uploads").getPost().getOperationId())
            .isEqualTo("prepareCollaborationFileVersionUpload");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/revisions/{revisionId}:switch-current").getPost().getOperationId())
            .isEqualTo("switchCollaborationCurrentFileVersion");
        assertThat(openApi.getPaths().get(base + "/directories/{directoryId}:copy").getPost().getOperationId())
            .isEqualTo("copyCollaborationDirectory");
        assertThat(openApi.getPaths().get(base + "/batch").getPost().getOperationId())
            .isEqualTo("createCollaborationBatchFileTask");
        assertThat(openApi.getPaths().get(base + "/zip-tasks").getPost().getOperationId())
            .isEqualTo("prepareCollaborationZipTask");
        assertThat(openApi.getPaths().get(base + "/tasks/{taskId}").getGet().getOperationId())
            .isEqualTo("readCollaborationFileTask");
        assertThat(openApi.getPaths().get(base + "/tasks/{taskId}:cancel").getPost().getOperationId())
            .isEqualTo("cancelCollaborationFileTask");
        assertThat(openApi.getPaths().get(base + "/zip-tasks/{taskId}/download-tickets").getPost().getOperationId())
            .isEqualTo("createCollaborationZipDownloadTicket");
        assertThat(openApi.getPaths().get(base + "/zip-content/{ticket}").getGet().getOperationId())
            .isEqualTo("readCollaborationZipContent");
    }

    @Test
    void publishes_collaboration_activity_notifications_office_upload_nas_retry_and_related_files_contracts() {
        String base = "/api/collaboration/projects/{projectId}/files-v2";
        OpenAPI openApi = new OpenAPI().components(new Components()).paths(new Paths()
            .addPathItem("/api/collaboration/projects/{projectId}/bim-lw/activity", new PathItem().get(new Operation()))
            .addPathItem(base + "/notifications", new PathItem().get(new Operation()))
            .addPathItem(base + "/notifications/unread-count", new PathItem().get(new Operation()))
            .addPathItem(base + "/notifications/{notificationId}:read", new PathItem().patch(new Operation()))
            .addPathItem(base + "/uploads/{sessionId}/office-grants", new PathItem().post(new Operation()))
            .addPathItem("/api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}", new PathItem().put(new Operation()))
            .addPathItem(base + "/files/{fileId}/nas-preview", new PathItem().get(new Operation()))
            .addPathItem(base + "/files/{fileId}/nas-download", new PathItem().get(new Operation()))
            .addPathItem(base + "/files/{fileId}/revisions/{revisionId}/preview-tasks:retry", new PathItem().post(new Operation()))
            .addPathItem(base + "/files/{fileId}/related-files", new PathItem().get(new Operation()))
            .addPathItem(base + "/files/{fileId}/related-files/{relatedFileId}/add", new PathItem().post(new Operation()))
            .addPathItem(base + "/files/{fileId}/related-files/{relatedFileId}/remove", new PathItem().post(new Operation()))
        );

        UnifiedFileContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getComponents().getSchemas().keySet()).contains(
            "UnifiedFileStorageState",
            "CollaborationModelActivityStatus",
            "CollaborationModelActivityItem",
            "CollaborationModelActivityPage",
            "CollaborationFileNotificationItem",
            "CollaborationFileNotificationPage",
            "CollaborationFileNotificationUnreadCount",
            "OfficeUploadGrant",
            "RelatedFileLink",
            "RelatedFilesPage"
        );
        assertThat(openApi.getPaths().get("/api/collaboration/projects/{projectId}/bim-lw/activity").getGet().getOperationId())
            .isEqualTo("listCollaborationModelActivity");
        assertThat(openApi.getPaths().get(base + "/notifications").getGet().getOperationId())
            .isEqualTo("listCollaborationFileNotifications");
        assertThat(openApi.getPaths().get(base + "/notifications/unread-count").getGet().getOperationId())
            .isEqualTo("countCollaborationUnreadFileNotifications");
        assertThat(openApi.getPaths().get(base + "/notifications/{notificationId}:read").getPatch().getOperationId())
            .isEqualTo("markCollaborationFileNotificationRead");
        assertThat(openApi.getPaths().get(base + "/uploads/{sessionId}/office-grants").getPost().getOperationId())
            .isEqualTo("issueCollaborationOfficeUploadGrant");
        assertThat(openApi.getPaths().get("/api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}").getPut().getOperationId())
            .isEqualTo("storeOfficeUploadPart");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/nas-preview").getGet().getOperationId())
            .isEqualTo("previewCollaborationCurrentNasFile");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/nas-download").getGet().getOperationId())
            .isEqualTo("downloadCollaborationCurrentNasFile");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/revisions/{revisionId}/preview-tasks:retry").getPost().getOperationId())
            .isEqualTo("retryCollaborationRevisionOfficePreview");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/related-files").getGet().getOperationId())
            .isEqualTo("listCollaborationRelatedFiles");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/related-files/{relatedFileId}/add").getPost().getOperationId())
            .isEqualTo("addCollaborationRelatedFile");
        assertThat(openApi.getPaths().get(base + "/files/{fileId}/related-files/{relatedFileId}/remove").getPost().getOperationId())
            .isEqualTo("removeCollaborationRelatedFile");
    }
}
