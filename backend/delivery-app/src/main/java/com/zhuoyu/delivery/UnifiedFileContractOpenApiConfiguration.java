package com.zhuoyu.delivery;

import com.zhuoyu.delivery.mobile.file.MobileUnifiedFileRoutes;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchMatchType;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class UnifiedFileContractOpenApiConfiguration {

    private static final List<String> ID_FIELDS = List.of(
        "directoryId",
        "parentId",
        "fileId",
        "revisionId",
        "trashEntryId",
        "copyTaskId",
        "zipTaskId",
        "uploadSessionId"
    );

    @Bean
    OpenApiCustomizer unifiedFileContractOpenApiCustomizer() {
        return UnifiedFileContractOpenApiConfiguration::customize;
    }

    static void customize(OpenAPI openApi) {
        Components components = openApi.getComponents();
        if (components == null) {
            components = new Components();
            openApi.setComponents(components);
        }
        if (components.getSchemas() == null) {
            components.setSchemas(new LinkedHashMap<>());
        }

        addEnum(components, "FileAction", Arrays.stream(FileAction.values()).map(Enum::name).toList());
        addEnum(
            components,
            "FileAvailabilityReason",
            Arrays.stream(FileAvailabilityReason.values()).map(Enum::name).toList()
        );
        addEnum(
            components,
            "UnifiedFileErrorCode",
            Arrays.stream(UnifiedFileErrorCode.values()).map(Enum::name).toList()
        );
        addEnum(
            components,
            "FileSearchScope",
            Arrays.stream(FileSearchScope.values()).map(Enum::name).toList()
        );
        addEnum(
            components,
            "FileSearchMatchType",
            Arrays.stream(FileSearchMatchType.values()).map(Enum::name).toList()
        );
        addEnum(
            components,
            "FileDirectoryIdentityMode",
            Arrays.stream(FileDirectoryIdentityMode.values()).map(Enum::name).toList()
        );
        addEnum(
            components,
            "FileThumbnailSource",
            Arrays.stream(FileThumbnailSource.values()).map(Enum::name).toList()
        );
        addEnum(
            components,
            "UnifiedFileStorageState",
            List.of(
                "OBJECT_STORED",
                "NAS_ONLY",
                "NAS_READ_ONLY",
                "OBJECT_REPAIR_REQUIRED",
                "NOT_APPLICABLE"
            )
        );
        addEnum(
            components,
            "CollaborationModelActivityStatus",
            List.of("QUEUED", "RUNNING", "READY", "FAILED", "CANCELLED")
        );
        components.addSchemas("UnifiedFileResourceIdentity", resourceIdentitySchema());
        components.addSchemas("UnifiedFileResourceAccess", resourceAccessSchema());
        components.addSchemas("UnifiedFileContentSafety", contentSafetySchema());
        components.addSchemas("UnifiedFileBreadcrumb", breadcrumbSchema());
        components.addSchemas("UnifiedFileBrowserEntry", browserEntrySchema());
        components.addSchemas("UnifiedFileBrowserPage", browserPageSchema());
        components.addSchemas("UnifiedFileDetail", fileDetailSchema());
        components.addSchemas("UnifiedFileAccessTicket", fileAccessTicketSchema());
        components.addSchemas("UnifiedFileThumbnail", thumbnailSchema());
        components.addSchemas(
            "UnifiedFileThumbnailAccessTicket",
            thumbnailAccessTicketSchema()
        );
        components.addSchemas("UnifiedFileCreateDirectoryRequest", createDirectoryRequestSchema());
        components.addSchemas("UnifiedFileRenameRequest", renameRequestSchema());
        components.addSchemas("UnifiedFileMoveRequest", moveRequestSchema());
        components.addSchemas("UnifiedFileCopyFileRequest", copyFileRequestSchema());
        components.addSchemas("UnifiedFileTrashRequest", trashRequestSchema());
        components.addSchemas("UnifiedFileRestoreRequest", restoreRequestSchema());
        components.addSchemas("UnifiedFileCommandResult", commandResultSchema());
        components.addSchemas("UnifiedFileTrashEntry", trashEntrySchema());
        components.addSchemas("UnifiedFileTrashPage", trashPageSchema());
        components.addSchemas("UnifiedFilePrepareUploadEntry", prepareUploadEntrySchema());
        components.addSchemas("UnifiedFilePrepareUploadRequest", prepareUploadRequestSchema());
        components.addSchemas("UnifiedFileUploadEntry", uploadEntrySchema());
        components.addSchemas("UnifiedFileUploadSession", uploadSessionSchema());
        components.addSchemas("UnifiedFileUploadPart", uploadPartSchema());
        components.addSchemas("UnifiedFileProjectChange", projectChangeSchema());
        components.addSchemas("UnifiedFileProjectChanges", projectChangesSchema());
        components.addSchemas("UnifiedFileFileVersion", fileVersionSchema());
        components.addSchemas("UnifiedFileFileVersionPage", fileVersionPageSchema());
        components.addSchemas(
            "UnifiedFilePrepareVersionUploadRequest",
            prepareVersionUploadRequestSchema()
        );
        components.addSchemas(
            "UnifiedFileSwitchCurrentVersionRequest",
            switchCurrentVersionRequestSchema()
        );
        components.addSchemas("UnifiedFileDirectoryCopyRequest", directoryCopyRequestSchema());
        components.addSchemas("UnifiedFileBatchCommandItem", batchCommandItemSchema());
        components.addSchemas("UnifiedFileBatchCommandRequest", batchCommandRequestSchema());
        components.addSchemas("UnifiedFileBatchCommandItemResult", batchCommandItemResultSchema());
        components.addSchemas("UnifiedFileBatchCommandResult", batchCommandResultSchema());
        components.addSchemas("UnifiedFileZipSelection", zipSelectionSchema());
        components.addSchemas("UnifiedFileZipPrepareRequest", zipPrepareRequestSchema());
        components.addSchemas("UnifiedFileCancelTaskRequest", cancelTaskRequestSchema());
        components.addSchemas("UnifiedFileFileTaskFailure", fileTaskFailureSchema());
        components.addSchemas("UnifiedFileFileTask", fileTaskSchema());
        components.addSchemas("UnifiedFileZipDownloadTicket", zipDownloadTicketSchema());
        components.addSchemas("CollaborationModelActivityItem", collaborationModelActivityItemSchema());
        components.addSchemas("CollaborationModelActivityPage", collaborationModelActivityPageSchema());
        components.addSchemas("CollaborationFileNotificationItem", collaborationFileNotificationItemSchema());
        components.addSchemas("CollaborationFileNotificationPage", collaborationFileNotificationPageSchema());
        components.addSchemas(
            "CollaborationFileNotificationUnreadCount",
            collaborationFileNotificationUnreadCountSchema()
        );
        components.addSchemas("OfficeUploadGrant", officeUploadGrantSchema());
        components.addSchemas("RelatedFileLink", relatedFileLinkSchema());
        components.addSchemas("RelatedFilesPage", relatedFilesPageSchema());
        requireRuntimeBrowserPageCurrentDirectoryAccess(components);
        freezeMobileFileAccessOperationIds(openApi);
        freezeCollaborationFileCommandOperationIds(openApi);
    }

    private static void requireRuntimeBrowserPageCurrentDirectoryAccess(Components components) {
        Schema<?> browserPage = components.getSchemas().get("BrowserPage");
        if (browserPage == null) {
            return;
        }
        browserPage.addProperty(
            "currentDirectoryAccess",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceAccess")
        );
        List<String> required = new ArrayList<>(
            browserPage.getRequired() == null ? List.of() : browserPage.getRequired()
        );
        if (!required.contains("currentDirectoryAccess")) {
            required.add("currentDirectoryAccess");
        }
        browserPage.setRequired(required);
    }

    private static void freezeMobileFileAccessOperationIds(OpenAPI openApi) {
        if (openApi.getPaths() == null) {
            return;
        }
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.CURRENT_PREVIEW_TICKET,
            true,
            "createMobileCurrentFilePreviewTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.CURRENT_DOWNLOAD_TICKET,
            true,
            "createMobileCurrentFileDownloadTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.REVISION_PREVIEW_TICKET,
            true,
            "createMobileRevisionFilePreviewTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.REVISION_DOWNLOAD_TICKET,
            true,
            "createMobileRevisionFileDownloadTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.CONTENT,
            false,
            "readMobileFileAccessTicketContent"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.THUMBNAIL_TICKET,
            true,
            "createMobileCurrentFileThumbnailTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.THUMBNAIL_CONTENT,
            false,
            "readMobileCurrentFileThumbnailContent"
        );
    }

    private static void freezeCollaborationFileCommandOperationIds(OpenAPI openApi) {
        if (openApi.getPaths() == null) {
            return;
        }
        String base = "/api/collaboration/projects/{projectId}/files-v2";
        setOperationId(openApi, base + "/directories", "POST", "createCollaborationDirectory");
        setOperationId(openApi, base + "/directories/{directoryId}/name", "PATCH", "renameCollaborationDirectory");
        setOperationId(openApi, base + "/directories/{directoryId}:move", "POST", "moveCollaborationDirectory");
        setOperationId(openApi, base + "/directories/{directoryId}:trash", "POST", "trashCollaborationDirectory");
        setOperationId(openApi, base + "/files/{fileId}/name", "PATCH", "renameCollaborationFile");
        setOperationId(openApi, base + "/files/{fileId}:move", "POST", "moveCollaborationFile");
        setOperationId(openApi, base + "/files/{fileId}:copy", "POST", "copyCollaborationFile");
        setOperationId(openApi, base + "/files/{fileId}:trash", "POST", "trashCollaborationFile");
        setOperationId(openApi, base + "/trash", "GET", "listCollaborationTrash");
        setOperationId(openApi, base + "/trash/{trashEntryId}:restore", "POST", "restoreCollaborationResource");
        setOperationId(openApi, base + "/uploads", "POST", "prepareCollaborationUpload");
        setOperationId(openApi, base + "/uploads/{sessionId}", "GET", "readCollaborationUploadSession");
        setOperationId(
            openApi,
            base + "/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}",
            "PUT",
            "storeCollaborationUploadPart"
        );
        setOperationId(
            openApi,
            base + "/uploads/{sessionId}/entries/{entryOrdinal}:finalize",
            "POST",
            "finalizeCollaborationUploadEntry"
        );
        setOperationId(
            openApi,
            base + "/uploads/{sessionId}/entries/{entryOrdinal}:conflict",
            "POST",
            "resolveCollaborationUploadConflict"
        );
        setOperationId(
            openApi,
            base + "/uploads/{sessionId}:{action}",
            "POST",
            "changeCollaborationUploadState"
        );
        setOperationId(openApi, base + "/changes", "GET", "readCollaborationProjectChanges");
        setOperationId(openApi, base + "/files/{fileId}/versions", "GET", "listCollaborationFileVersions");
        setOperationId(openApi, base + "/files/{fileId}/versions/uploads", "POST", "prepareCollaborationFileVersionUpload");
        setOperationId(openApi, base + "/files/{fileId}/revisions/{revisionId}:switch-current", "POST", "switchCollaborationCurrentFileVersion");
        setOperationId(openApi, base + "/directories/{directoryId}:copy", "POST", "copyCollaborationDirectory");
        setOperationId(openApi, base + "/batch", "POST", "createCollaborationBatchFileTask");
        setOperationId(openApi, base + "/zip-tasks", "POST", "prepareCollaborationZipTask");
        setOperationId(openApi, base + "/tasks/{taskId}", "GET", "readCollaborationFileTask");
        setOperationId(openApi, base + "/tasks/{taskId}:cancel", "POST", "cancelCollaborationFileTask");
        setOperationId(openApi, base + "/zip-tasks/{taskId}/download-tickets", "POST", "createCollaborationZipDownloadTicket");
        setOperationId(openApi, base + "/zip-content/{ticket}", "GET", "readCollaborationZipContent");
        setOperationId(openApi, base + "/files/{fileId}/thumbnail-tickets", "POST", "createCollaborationCurrentFileThumbnailTicket");
        setOperationId(openApi, base + "/files/{fileId}/thumbnail-content/{ticket}", "GET", "readCollaborationCurrentFileThumbnailContent");
        setOperationId(openApi, base + "/files/{fileId}/nas-preview", "GET", "previewCollaborationCurrentNasFile");
        setOperationId(openApi, base + "/files/{fileId}/nas-download", "GET", "downloadCollaborationCurrentNasFile");
        setOperationId(openApi, base + "/files/{fileId}/revisions/{revisionId}/preview-tasks:retry", "POST", "retryCollaborationRevisionOfficePreview");
        setOperationId(openApi, base + "/files/{fileId}/related-files", "GET", "listCollaborationRelatedFiles");
        setOperationId(openApi, base + "/files/{fileId}/related-files/{relatedFileId}/add", "POST", "addCollaborationRelatedFile");
        setOperationId(openApi, base + "/files/{fileId}/related-files/{relatedFileId}/remove", "POST", "removeCollaborationRelatedFile");
        setOperationId(openApi, base + "/notifications", "GET", "listCollaborationFileNotifications");
        setOperationId(openApi, base + "/notifications/unread-count", "GET", "countCollaborationUnreadFileNotifications");
        setOperationId(openApi, base + "/notifications/{notificationId}:read", "PATCH", "markCollaborationFileNotificationRead");
        setOperationId(openApi, base + "/uploads/{sessionId}/office-grants", "POST", "issueCollaborationOfficeUploadGrant");
        setOperationId(
            openApi,
            "/api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}",
            "PUT",
            "storeOfficeUploadPart"
        );
        setOperationId(
            openApi,
            "/api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}",
            "PUT",
            "storeOfficeUploadPart"
        );
        setOperationId(
            openApi,
            "/api/collaboration/projects/{projectId}/bim-lw/activity",
            "GET",
            "listCollaborationModelActivity"
        );
    }

    private static void setOperationId(
        OpenAPI openApi,
        String path,
        String method,
        String operationId
    ) {
        PathItem item = openApi.getPaths().get(path);
        if (item == null) {
            return;
        }
        Operation operation = switch (method) {
            case "GET" -> item.getGet();
            case "POST" -> item.getPost();
            case "PATCH" -> item.getPatch();
            case "PUT" -> item.getPut();
            default -> null;
        };
        if (operation != null) {
            operation.setOperationId(operationId);
        }
    }

    private static void setOperationId(
        OpenAPI openApi,
        String path,
        boolean post,
        String operationId
    ) {
        PathItem item = openApi.getPaths().get(path);
        if (item == null) {
            return;
        }
        Operation operation = post ? item.getPost() : item.getGet();
        if (operation != null) {
            operation.setOperationId(operationId);
        }
    }

    private static ObjectSchema resourceIdentitySchema() {
        ObjectSchema schema = new ObjectSchema();
        ID_FIELDS.forEach(field -> schema.addProperty(field, new StringSchema().nullable(true)));
        schema.setRequired(ID_FIELDS);
        schema.setDescription("Opaque stable identities. Legacy paths and database row ids are not wire identifiers.");
        return schema;
    }

    private static ObjectSchema resourceAccessSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty(
            "identity",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceIdentity")
        );
        schema.addProperty("resourceType", new StringSchema()._enum(List.of("DIRECTORY", "FILE")));
        schema.addProperty("lifecycleState", new StringSchema());
        schema.addProperty("storageState", ref("UnifiedFileStorageState"));
        schema.addProperty(
            "availabilityReason",
            new Schema<>().$ref("#/components/schemas/FileAvailabilityReason")
        );
        schema.addProperty(
            "allowedActions",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/FileAction"))
        );
        schema.addProperty("rowVersion", new IntegerSchema().format("int64").nullable(true));
        schema.addProperty("contentSafety",new ComposedSchema().addAllOfItem(ref("UnifiedFileContentSafety")).nullable(true));
        schema.setRequired(List.of(
            "projectId",
            "identity",
            "resourceType",
            "lifecycleState",
            "storageState",
            "availabilityReason",
            "allowedActions",
            "rowVersion"
        ));
        return schema;
    }

    private static ObjectSchema contentSafetySchema() {
        return objectSchema(List.of("integrityState","scanState","scannedAt"),
            "integrityState", new StringSchema()._enum(List.of("VERIFIED","UNKNOWN")),
            "scanState", new StringSchema()._enum(List.of("SAFE","NOT_SCANNED","REJECTED","UNKNOWN")),
            "scannedAt", new StringSchema().format("date-time").nullable(true));
    }

    private static ObjectSchema createDirectoryRequestSchema() {
        return objectSchema(
            List.of("parentDirectoryId", "name", "expectedParentRowVersion"),
            "parentDirectoryId", new StringSchema(),
            "name", new StringSchema(),
            "expectedParentRowVersion", int64()
        );
    }

    private static ObjectSchema renameRequestSchema() {
        return objectSchema(
            List.of("name", "expectedRowVersion"),
            "name", new StringSchema(),
            "expectedRowVersion", int64()
        );
    }

    private static ObjectSchema moveRequestSchema() {
        return objectSchema(
            List.of("targetDirectoryId", "expectedRowVersion", "expectedTargetRowVersion"),
            "targetDirectoryId", new StringSchema(),
            "expectedRowVersion", int64(),
            "expectedTargetRowVersion", int64()
        );
    }

    private static ObjectSchema copyFileRequestSchema() {
        return objectSchema(
            List.of(
                "targetDirectoryId", "targetName", "expectedSourceRowVersion",
                "expectedTargetRowVersion"
            ),
            "targetDirectoryId", new StringSchema(),
            "targetName", new StringSchema().nullable(true),
            "expectedSourceRowVersion", int64(),
            "expectedTargetRowVersion", int64()
        );
    }

    private static ObjectSchema trashRequestSchema() {
        return objectSchema(
            List.of("reason", "expectedRowVersion"),
            "reason", new StringSchema().nullable(true),
            "expectedRowVersion", int64()
        );
    }

    private static ObjectSchema restoreRequestSchema() {
        return objectSchema(
            List.of("expectedRowVersion"),
            "expectedRowVersion", int64()
        );
    }

    private static ObjectSchema commandResultSchema() {
        return objectSchema(
            List.of("projectId", "action", "resource", "name", "state"),
            "projectId", new StringSchema(),
            "action", ref("FileAction"),
            "resource", ref("UnifiedFileResourceAccess"),
            "name", new StringSchema(),
            "state", new StringSchema()
        );
    }

    private static ObjectSchema trashEntrySchema() {
        return objectSchema(
            List.of(
                "trashEntryId", "targetType", "displayName", "state", "reason",
                "expiresAt", "createdAt", "rowVersion"
            ),
            "trashEntryId", new StringSchema(),
            "targetType", new StringSchema()._enum(List.of("FILE", "DIRECTORY")),
            "displayName", new StringSchema(),
            "state", new StringSchema(),
            "reason", new StringSchema().nullable(true),
            "expiresAt", dateTime(true),
            "createdAt", dateTime(true),
            "rowVersion", int64()
        );
    }

    private static ObjectSchema trashPageSchema() {
        return objectSchema(
            List.of("items", "nextCursor", "hasMore"),
            "items", new ArraySchema().items(ref("UnifiedFileTrashEntry")),
            "nextCursor", new StringSchema().nullable(true),
            "hasMore", new BooleanSchema()
        );
    }

    private static ObjectSchema prepareUploadEntrySchema() {
        return objectSchema(
            List.of(
                "targetDirectoryId", "expectedTargetRowVersion", "requestedRelativePath",
                "originalName", "contentType", "declaredSizeBytes", "declaredChecksum"
            ),
            "targetDirectoryId", new StringSchema(),
            "expectedTargetRowVersion", int64(),
            "requestedRelativePath", new StringSchema(),
            "originalName", new StringSchema(),
            "contentType", new StringSchema().nullable(true),
            "declaredSizeBytes", int64(),
            "declaredChecksum", new StringSchema()
        );
    }

    private static ObjectSchema prepareUploadRequestSchema() {
        return objectSchema(
            List.of("entries"),
            "entries", new ArraySchema().items(ref("UnifiedFilePrepareUploadEntry"))
        );
    }

    private static ObjectSchema uploadEntrySchema() {
        return objectSchema(
            List.of(
                "entryOrdinal", "requestedRelativePath", "originalName", "contentType",
                "state", "sizeBytes", "chunkSizeBytes", "partCount",
                "receivedPartNumbers", "targetDirectoryId"
            ),
            "entryOrdinal", new IntegerSchema().format("int32"),
            "requestedRelativePath", new StringSchema(),
            "originalName", new StringSchema(),
            "contentType", new StringSchema().nullable(true),
            "state", new StringSchema(),
            "sizeBytes", int64(),
            "chunkSizeBytes", int64(),
            "partCount", new IntegerSchema().format("int32"),
            "receivedPartNumbers", new ArraySchema().items(new IntegerSchema().format("int32")),
            "targetDirectoryId", new StringSchema()
        );
    }

    private static ObjectSchema uploadSessionSchema() {
        return objectSchema(
            List.of("sessionId", "projectId", "state", "expiresAt", "entries"),
            "sessionId", new StringSchema(),
            "projectId", new StringSchema(),
            "state", new StringSchema(),
            "expiresAt", dateTime(true),
            "entries", new ArraySchema().items(ref("UnifiedFileUploadEntry"))
        );
    }

    private static ObjectSchema uploadPartSchema() {
        return objectSchema(
            List.of("partNumber", "receivedBytes", "idempotent", "state"),
            "partNumber", new IntegerSchema().format("int32"),
            "receivedBytes", int64(),
            "idempotent", new BooleanSchema(),
            "state", new StringSchema()
        );
    }

    private static ObjectSchema projectChangeSchema() {
        return objectSchema(
            List.of("cursor", "eventType", "resourceType", "occurredAt"),
            "cursor", new StringSchema(),
            "eventType", new StringSchema(),
            "resourceType", new StringSchema(),
            "occurredAt", dateTime(false)
        );
    }

    private static ObjectSchema projectChangesSchema() {
        return objectSchema(
            List.of(
                "items", "nextCursor", "cursorExpiresAt", "hasMore", "requiresFullRefresh"
            ),
            "items", new ArraySchema().items(ref("UnifiedFileProjectChange")),
            "nextCursor", new StringSchema(),
            "cursorExpiresAt", dateTime(false),
            "hasMore", new BooleanSchema(),
            "requiresFullRefresh", new BooleanSchema()
        );
    }

    private static ObjectSchema fileVersionSchema() {
        return objectSchema(
            List.of(
                "revisionId", "revisionNumber", "versionLabel", "originalName", "contentType",
                "sizeBytes", "checksum", "status", "uploadedAt", "processedAt", "current"
            ),
            "revisionId", new StringSchema(),
            "revisionNumber", new IntegerSchema().format("int32"),
            "versionLabel", new StringSchema().nullable(true),
            "originalName", new StringSchema(),
            "contentType", new StringSchema().nullable(true),
            "sizeBytes", int64(),
            "checksum", new StringSchema(),
            "status", new StringSchema(),
            "uploadedAt", dateTime(true),
            "processedAt", dateTime(true),
            "current", new BooleanSchema()
        );
    }

    private static ObjectSchema fileVersionPageSchema() {
        return objectSchema(
            List.of("projectId", "fileId", "currentRevisionId", "fileRowVersion", "items"),
            "projectId", new StringSchema(),
            "fileId", new StringSchema(),
            "currentRevisionId", new StringSchema().nullable(true),
            "fileRowVersion", int64().nullable(true),
            "items", new ArraySchema().items(ref("UnifiedFileFileVersion"))
        );
    }

    private static ObjectSchema prepareVersionUploadRequestSchema() {
        return objectSchema(
            List.of("expectedFileRowVersion", "contentType", "declaredSizeBytes", "declaredChecksum"),
            "expectedFileRowVersion", int64(),
            "contentType", new StringSchema().nullable(true),
            "declaredSizeBytes", int64(),
            "declaredChecksum", new StringSchema()
        );
    }

    private static ObjectSchema switchCurrentVersionRequestSchema() {
        return objectSchema(
            List.of("expectedFileRowVersion"),
            "expectedFileRowVersion", int64()
        );
    }

    private static ObjectSchema directoryCopyRequestSchema() {
        return objectSchema(
            List.of(
                "targetDirectoryId", "targetName", "expectedSourceRowVersion",
                "expectedTargetRowVersion"
            ),
            "targetDirectoryId", new StringSchema(),
            "targetName", new StringSchema().nullable(true),
            "expectedSourceRowVersion", int64(),
            "expectedTargetRowVersion", int64()
        );
    }

    private static ObjectSchema batchCommandItemSchema() {
        return objectSchema(
            List.of("resourceType", "resourceId", "targetName", "expectedRowVersion"),
            "resourceType", new StringSchema()._enum(List.of("FILE", "DIRECTORY")),
            "resourceId", new StringSchema(),
            "targetName", new StringSchema().nullable(true),
            "expectedRowVersion", int64()
        );
    }

    private static ObjectSchema batchCommandRequestSchema() {
        return objectSchema(
            List.of("action", "targetDirectoryId", "expectedTargetRowVersion", "items"),
            "action", new StringSchema()._enum(List.of("MOVE", "COPY", "TRASH")),
            "targetDirectoryId", new StringSchema().nullable(true),
            "expectedTargetRowVersion", int64().nullable(true),
            "items", new ArraySchema().items(ref("UnifiedFileBatchCommandItem"))
        );
    }

    private static ObjectSchema batchCommandItemResultSchema() {
        return objectSchema(
            List.of(
                "itemOrdinal", "resourceType", "resourceId", "state", "errorCode",
                "message", "result"
            ),
            "itemOrdinal", new IntegerSchema().format("int32"),
            "resourceType", new StringSchema(),
            "resourceId", new StringSchema(),
            "state", new StringSchema(),
            "errorCode", new StringSchema().nullable(true),
            "message", new StringSchema().nullable(true),
            "result", ref("UnifiedFileCommandResult").nullable(true)
        );
    }

    private static ObjectSchema batchCommandResultSchema() {
        return objectSchema(
            List.of("projectId", "taskId", "action", "items"),
            "projectId", new StringSchema(),
            "taskId", new StringSchema(),
            "action", new StringSchema(),
            "items", new ArraySchema().items(ref("UnifiedFileBatchCommandItemResult"))
        );
    }

    private static ObjectSchema zipSelectionSchema() {
        return objectSchema(
            List.of("resourceType", "resourceId", "revisionId", "expectedRowVersion"),
            "resourceType", new StringSchema()._enum(List.of("FILE", "DIRECTORY")),
            "resourceId", new StringSchema(),
            "revisionId", new StringSchema().nullable(true),
            "expectedRowVersion", int64()
        );
    }

    private static ObjectSchema zipPrepareRequestSchema() {
        return objectSchema(
            List.of("selections"),
            "selections", new ArraySchema().items(ref("UnifiedFileZipSelection"))
        );
    }

    private static ObjectSchema cancelTaskRequestSchema() {
        return objectSchema(
            List.of("expectedRowVersion"),
            "expectedRowVersion", int64()
        );
    }

    private static ObjectSchema fileTaskFailureSchema() {
        return objectSchema(
            List.of("itemOrdinal", "resourceType", "resourceId", "errorCode", "message"),
            "itemOrdinal", new IntegerSchema().format("int32"),
            "resourceType", new StringSchema(),
            "resourceId", new StringSchema(),
            "errorCode", new StringSchema(),
            "message", new StringSchema()
        );
    }

    private static ObjectSchema fileTaskSchema() {
        return objectSchema(
            List.of(
                "projectId", "taskId", "taskType", "state", "totalItems",
                "completedItems", "failedItems", "totalBytes", "completedBytes",
                "cancellable", "expiresAt", "rowVersion", "action", "items", "failures"
            ),
            "projectId", new StringSchema(),
            "taskId", new StringSchema(),
            "taskType", new StringSchema()._enum(List.of("DIRECTORY_COPY", "BATCH", "ZIP")),
            "state", new StringSchema(),
            "totalItems", new IntegerSchema().format("int32"),
            "completedItems", new IntegerSchema().format("int32"),
            "failedItems", new IntegerSchema().format("int32"),
            "totalBytes", int64(),
            "completedBytes", int64(),
            "cancellable", new BooleanSchema(),
            "expiresAt", dateTime(true),
            "rowVersion", int64(),
            "action", new StringSchema().nullable(true),
            "items", new ArraySchema().items(ref("UnifiedFileBatchCommandItemResult")),
            "failures", new ArraySchema().items(ref("UnifiedFileFileTaskFailure"))
        );
    }

    private static ObjectSchema zipDownloadTicketSchema() {
        return objectSchema(
            List.of("projectId", "zipTaskId", "contentPath", "expiresAt", "rangeSupported"),
            "projectId", new StringSchema(),
            "zipTaskId", new StringSchema(),
            "contentPath", new StringSchema(),
            "expiresAt", dateTime(false),
            "rangeSupported", new BooleanSchema()
        );
    }

    private static ObjectSchema collaborationModelActivityItemSchema() {
        return objectSchema(
            List.of("id", "status", "title", "message", "updatedAt", "progressPercent"),
            "id", new StringSchema(),
            "status", ref("CollaborationModelActivityStatus"),
            "title", new StringSchema(),
            "message", new StringSchema(),
            "updatedAt", dateTime(false),
            "progressPercent", new IntegerSchema().format("int32").nullable(true)
        );
    }

    private static ObjectSchema collaborationModelActivityPageSchema() {
        return objectSchema(
            List.of("projectId", "items"),
            "projectId", new StringSchema(),
            "items", new ArraySchema().items(ref("CollaborationModelActivityItem"))
        );
    }

    private static ObjectSchema collaborationFileNotificationItemSchema() {
        return objectSchema(
            List.of("id", "title", "message", "createdAt", "readAt"),
            "id", new StringSchema(),
            "title", new StringSchema(),
            "message", new StringSchema(),
            "createdAt", dateTime(false),
            "readAt", dateTime(true)
        );
    }

    private static ObjectSchema collaborationFileNotificationPageSchema() {
        return objectSchema(
            List.of("items", "unreadCount"),
            "items", new ArraySchema().items(ref("CollaborationFileNotificationItem")),
            "unreadCount", int64()
        );
    }

    private static ObjectSchema collaborationFileNotificationUnreadCountSchema() {
        return objectSchema(
            List.of("unreadCount"),
            "unreadCount", int64()
        );
    }

    private static ObjectSchema officeUploadGrantSchema() {
        return objectSchema(
            List.of("grant", "expiresAt"),
            "grant", new StringSchema(),
            "expiresAt", dateTime(false)
        );
    }

    private static ObjectSchema relatedFileLinkSchema() {
        return objectSchema(
            List.of("fileId", "name", "locationLabel"),
            "fileId", new StringSchema(),
            "name", new StringSchema(),
            "locationLabel", new StringSchema().nullable(true)
        );
    }

    private static ObjectSchema relatedFilesPageSchema() {
        return objectSchema(
            List.of("editable", "files", "nextCursor"),
            "editable", new BooleanSchema(),
            "files", new ArraySchema().items(ref("RelatedFileLink")),
            "nextCursor", new StringSchema().nullable(true)
        );
    }

    private static ObjectSchema breadcrumbSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("directoryId", new StringSchema());
        schema.addProperty("name", new StringSchema());
        schema.setRequired(List.of("directoryId", "name"));
        return schema;
    }

    private static ObjectSchema browserEntrySchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty(
            "access",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceAccess")
        );
        schema.addProperty("name", new StringSchema());
        schema.addProperty("extension", new StringSchema().nullable(true));
        schema.addProperty("mimeType", new StringSchema().nullable(true));
        schema.addProperty("sizeBytes", new IntegerSchema().format("int64").nullable(true));
        schema.addProperty("revisionNumber", new IntegerSchema().format("int32").nullable(true));
        schema.addProperty("modifiedAt", new StringSchema().format("date-time").nullable(true));
        schema.addProperty("hasChildren", new BooleanSchema());
        schema.addProperty("locationLabel", new StringSchema().nullable(true));
        schema.addProperty("platformAssetCode", new StringSchema().nullable(true));
        schema.addProperty(
            "matchType",
            new ComposedSchema()
                .addAllOfItem(ref("FileSearchMatchType"))
                .nullable(true)
        );
        schema.addProperty("matchedValue", new StringSchema().nullable(true));
        schema.addProperty(
            "breadcrumbs",
            new ArraySchema()
                .items(ref("UnifiedFileBreadcrumb"))
                .nullable(true)
        );
        schema.addProperty("bimPreviewReady", new BooleanSchema().nullable(true));
        schema.setRequired(List.of(
            "access",
            "name",
            "extension",
            "mimeType",
            "sizeBytes",
            "revisionNumber",
            "modifiedAt",
            "hasChildren",
            "locationLabel",
            "platformAssetCode",
            "matchType",
            "matchedValue",
            "breadcrumbs"
        ));
        return schema;
    }

    private static ObjectSchema browserPageSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty("directoryId", new StringSchema());
        schema.addProperty(
            "currentDirectoryAccess",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceAccess")
        );
        schema.addProperty(
            "identityMode",
            new Schema<>().$ref("#/components/schemas/FileDirectoryIdentityMode")
        );
        schema.addProperty(
            "breadcrumbs",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/UnifiedFileBreadcrumb"))
        );
        schema.addProperty(
            "items",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/UnifiedFileBrowserEntry"))
        );
        schema.addProperty("nextCursor", new StringSchema().nullable(true));
        schema.addProperty("hasMore", new BooleanSchema());
        schema.addProperty("total", new IntegerSchema().format("int64"));
        schema.setRequired(List.of(
            "projectId",
            "directoryId",
            "currentDirectoryAccess",
            "identityMode",
            "breadcrumbs",
            "items",
            "nextCursor",
            "hasMore",
            "total"
        ));
        return schema;
    }

    private static ObjectSchema fileDetailSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty(
            "access",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceAccess")
        );
        schema.addProperty("name", new StringSchema());
        schema.addProperty("extension", new StringSchema().nullable(true));
        schema.addProperty("mimeType", new StringSchema().nullable(true));
        schema.addProperty("fileKind", new StringSchema().nullable(true));
        schema.addProperty("sizeBytes", new IntegerSchema().format("int64").nullable(true));
        schema.addProperty("revisionNumber", new IntegerSchema().format("int32").nullable(true));
        schema.addProperty("versionLabel", new StringSchema().nullable(true));
        schema.addProperty("disciplineCode", new StringSchema().nullable(true));
        schema.addProperty("businessCategory", new StringSchema().nullable(true));
        schema.addProperty("createdAt", new StringSchema().format("date-time").nullable(true));
        schema.addProperty("modifiedAt", new StringSchema().format("date-time").nullable(true));
        schema.addProperty("createdByName", new StringSchema().nullable(true));
        schema.addProperty("modifiedByName", new StringSchema().nullable(true));
        schema.addProperty("locationLabel", new StringSchema().nullable(true));
        schema.addProperty("previewState", new StringSchema());
        schema.addProperty("modelState", new StringSchema().nullable(true));
        schema.addProperty(
            "thumbnail",
            new ComposedSchema()
                .addAllOfItem(
                    new Schema<>().$ref("#/components/schemas/UnifiedFileThumbnail")
                )
                .nullable(true)
        );
        schema.setRequired(List.of(
            "access",
            "name",
            "extension",
            "mimeType",
            "fileKind",
            "sizeBytes",
            "revisionNumber",
            "versionLabel",
            "disciplineCode",
            "businessCategory",
            "createdAt",
            "modifiedAt",
            "createdByName",
            "modifiedByName",
            "locationLabel",
            "previewState",
            "modelState",
            "thumbnail"
        ));
        return schema;
    }

    private static ObjectSchema thumbnailSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty(
            "source",
            new Schema<>().$ref("#/components/schemas/FileThumbnailSource")
        );
        schema.addProperty("revisionId", new StringSchema());
        schema.addProperty("contentType", new StringSchema());
        schema.addProperty("width", new IntegerSchema().format("int32").nullable(true));
        schema.addProperty("height", new IntegerSchema().format("int32").nullable(true));
        schema.addProperty("updatedAt", new StringSchema().format("date-time").nullable(true));
        schema.setRequired(List.of(
            "source", "revisionId", "contentType", "width", "height", "updatedAt"
        ));
        schema.setDescription(
            "Current-revision thumbnail summary. Storage coordinates and checksums are excluded."
        );
        return schema;
    }

    private static ObjectSchema thumbnailAccessTicketSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty("fileId", new StringSchema());
        schema.addProperty("revisionId", new StringSchema());
        schema.addProperty("contentType", new StringSchema());
        schema.addProperty("contentPath", new StringSchema());
        schema.addProperty("expiresAt", new StringSchema().format("date-time"));
        schema.setRequired(List.of(
            "projectId", "fileId", "revisionId", "contentType", "contentPath", "expiresAt"
        ));
        schema.setDescription(
            "Short-lived opaque current-revision thumbnail ticket without storage coordinates."
        );
        return schema;
    }

    private static ObjectSchema fileAccessTicketSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty("fileId", new StringSchema());
        schema.addProperty("revisionId", new StringSchema().nullable(true));
        schema.addProperty("action", new Schema<>().$ref("#/components/schemas/FileAction"));
        schema.addProperty("contentPath", new StringSchema());
        schema.addProperty("expiresAt", new StringSchema().format("date-time"));
        schema.addProperty("rangeSupported", new BooleanSchema());
        schema.setRequired(List.of(
            "projectId",
            "fileId",
            "revisionId",
            "action",
            "contentPath",
            "expiresAt",
            "rangeSupported"
        ));
        schema.setDescription(
            "Short-lived opaque file access ticket. Storage location and credentials are never exposed."
        );
        return schema;
    }

    private static ObjectSchema objectSchema(List<String> required, Object... properties) {
        if (properties.length % 2 != 0) {
            throw new IllegalArgumentException("schema properties must use name/schema pairs");
        }
        ObjectSchema schema = new ObjectSchema();
        for (int index = 0; index < properties.length; index += 2) {
            schema.addProperty((String) properties[index], (Schema<?>) properties[index + 1]);
        }
        schema.setRequired(required);
        schema.setDescription(
            "Shared file-management contract. Identifiers are opaque and storage coordinates are excluded."
        );
        return schema;
    }

    private static Schema<?> ref(String name) {
        return new Schema<>().$ref("#/components/schemas/" + name);
    }

    private static Schema<?> int64() {
        return new IntegerSchema().format("int64");
    }

    private static Schema<?> dateTime(boolean nullable) {
        return new StringSchema().format("date-time").nullable(nullable);
    }

    private static void addEnum(Components components, String name, List<String> values) {
        components.addSchemas(name, new StringSchema()._enum(values));
    }
}
