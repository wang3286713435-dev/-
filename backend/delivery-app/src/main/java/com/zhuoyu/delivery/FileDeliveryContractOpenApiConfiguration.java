package com.zhuoyu.delivery;

import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDownloadMode;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryErrorCode;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryShareState;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Freezes provider-neutral file delivery contracts for every client identity. */
@Configuration
public class FileDeliveryContractOpenApiConfiguration {

    static final String DATAHUB_PREPARATIONS_PATH =
        "/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/preparations";
    static final String DATAHUB_PREPARATION_PATH =
        "/api/data-steward/file-delivery/projects/{projectId}/preparations/{preparationId}";
    static final String DATAHUB_DOWNLOAD_SESSION_PATH =
        "/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/download-sessions";
    static final String DATAHUB_DOWNLOAD_DECISION_PATH =
        "/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/download-decisions";
    static final String DATAHUB_REVISION_DOWNLOAD_DECISION_PATH =
        "/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}"
            + "/revisions/{revisionId}/download-decisions";
    static final String DATAHUB_SHARES_PATH =
        "/api/data-steward/file-delivery/projects/{projectId}/files/{fileId}/shares";
    static final String DATAHUB_SHARE_PATH =
        "/api/data-steward/file-delivery/projects/{projectId}/shares/{shareId}";
    static final String DATAHUB_SHARE_REVOKE_PATH = DATAHUB_SHARE_PATH + ":revoke";
    static final String DATAHUB_SHARE_RENEW_PATH = DATAHUB_SHARE_PATH + ":renew";
    static final String DATAHUB_USAGE_PATH = "/api/data-steward/file-delivery/cache-usage";
    static final String MOBILE_PREPARATIONS_PATH =
        "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/delivery-preparations";
    static final String MOBILE_PREPARATION_PATH =
        "/api/mobile/v1/projects/{projectId}/files-v2/delivery-preparations/{preparationId}";
    static final String MOBILE_DOWNLOAD_SESSION_PATH =
        "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/delivery-download-sessions";
    static final String MOBILE_DOWNLOAD_DECISION_PATH =
        "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-decisions";
    static final String MOBILE_REVISION_DOWNLOAD_DECISION_PATH =
        "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}"
            + "/revisions/{revisionId}/download-decisions";
    static final String COLLAB_DOWNLOAD_SESSION_PATH =
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/delivery-download-sessions";
    static final String COLLAB_DOWNLOAD_DECISION_PATH =
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/download-decisions";
    static final String COLLAB_REVISION_DOWNLOAD_DECISION_PATH =
        "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}"
            + "/revisions/{revisionId}/download-decisions";
    static final String MOBILE_SHARES_PATH =
        "/api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/shares";
    static final String MOBILE_SHARE_RESOLVE_PATH = MOBILE_SHARES_PATH + ":resolve";
    static final String MOBILE_SHARE_PATH =
        "/api/mobile/v1/projects/{projectId}/files-v2/shares/{shareId}";
    static final String MOBILE_SHARE_REVOKE_PATH = MOBILE_SHARE_PATH + ":revoke";
    static final String MOBILE_SHARE_RENEW_PATH = MOBILE_SHARE_PATH + ":renew";
    static final String MOBILE_SHARE_RETRY_PREPARATION_PATH =
        MOBILE_SHARE_PATH + ":retry-preparation";
    static final String PUBLIC_SHARE_PATH = "/api/public/file-shares/{shareToken}";
    static final String PUBLIC_ACCESS_PATH = PUBLIC_SHARE_PATH + "/access-sessions";
    static final String PUBLIC_DOWNLOAD_PATH =
        PUBLIC_ACCESS_PATH + "/{accessSessionId}/download-sessions";
    static final String PUBLIC_DOWNLOAD_RECEIPT_PATH =
        PUBLIC_SHARE_PATH + "/download-sessions/{downloadSessionId}:record-success";

    @Bean
    OpenApiCustomizer fileDeliveryContractOpenApiCustomizer() {
        return FileDeliveryContractOpenApiConfiguration::customize;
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

        addEnum(components, "FileDeliveryPreparationState", FileDeliveryPreparationState.values());
        addEnum(components, "FileDeliveryCacheState", FileDeliveryCacheState.values());
        addEnum(components, "FileDeliveryDownloadMode", FileDeliveryDownloadMode.values());
        addEnum(components, "FileDeliveryShareState", FileDeliveryShareState.values());
        addEnum(components, "FileDeliveryErrorCode", FileDeliveryErrorCode.values());
        components.addSchemas("FileDeliveryPreparation", preparationSchema());
        components.addSchemas("FileDeliveryShareCreateRequest", shareCreateRequestSchema());
        components.addSchemas("FileDeliveryShareRenewRequest", shareRenewRequestSchema());
        components.addSchemas("FileDeliveryShareCreateResult", shareCreateResultSchema());
        components.addSchemas("FileDeliveryShareResolveResult", shareResolveResultSchema());
        components.addSchemas("FileDeliveryShareGrant", shareGrantSchema());
        components.addSchemas("FileDeliveryShareAccessRequest", shareAccessRequestSchema());
        components.addSchemas("FileDeliveryPublicShareSummary", publicShareSummarySchema());
        components.addSchemas("FileDeliveryShareAccessSession", shareAccessSessionSchema());
        components.addSchemas("FileDeliveryShareDownloadSession", shareDownloadSessionSchema());
        components.addSchemas(
            "FileDeliveryShareDownloadReceiptRequest", shareDownloadReceiptRequestSchema()
        );
        components.addSchemas("FileDeliveryShareDownloadReceipt", shareDownloadReceiptSchema());
        components.addSchemas(
            "FileDeliveryAuthenticatedDownloadSession", authenticatedDownloadSessionSchema()
        );
        components.addSchemas(
            "FileDeliveryUnifiedDownloadDecision", unifiedDownloadDecisionSchema()
        );
        components.addSchemas("FileDeliveryCacheUsageSummary", cacheUsageSchema());
        components.addSchemas("FileDeliveryNotification", notificationSchema());

        setOperationId(openApi, DATAHUB_PREPARATIONS_PATH, "post", "createDataHubFileDeliveryPreparation");
        setOperationId(openApi, DATAHUB_PREPARATION_PATH, "get", "readDataHubFileDeliveryPreparation");
        setOperationId(openApi, DATAHUB_DOWNLOAD_SESSION_PATH, "post", "createDataHubFileDeliveryDownloadSession");
        setOperationId(openApi, DATAHUB_DOWNLOAD_DECISION_PATH, "post", "decideDataHubFileDownload");
        setOperationId(openApi, DATAHUB_REVISION_DOWNLOAD_DECISION_PATH, "post", "decideDataHubFileRevisionDownload");
        setOperationId(openApi, DATAHUB_SHARES_PATH, "post", "createDataHubFileShare");
        setOperationId(openApi, DATAHUB_SHARES_PATH, "get", "listDataHubFileShares");
        setOperationId(openApi, DATAHUB_SHARE_PATH, "get", "readDataHubFileShare");
        setOperationId(openApi, DATAHUB_SHARE_REVOKE_PATH, "post", "revokeDataHubFileShare");
        setOperationId(openApi, DATAHUB_SHARE_RENEW_PATH, "post", "renewDataHubFileShare");
        setOperationId(openApi, DATAHUB_USAGE_PATH, "get", "readDataHubFileDeliveryCacheUsage");
        setOperationId(openApi, MOBILE_PREPARATIONS_PATH, "post", "createMobileFileDeliveryPreparation");
        setOperationId(openApi, MOBILE_PREPARATION_PATH, "get", "readMobileFileDeliveryPreparation");
        setOperationId(openApi, MOBILE_DOWNLOAD_SESSION_PATH, "post", "createMobileFileDeliveryDownloadSession");
        setOperationId(openApi, MOBILE_DOWNLOAD_DECISION_PATH, "post", "decideMobileFileDownload");
        setOperationId(openApi, MOBILE_REVISION_DOWNLOAD_DECISION_PATH, "post", "decideMobileFileRevisionDownload");
        setOperationId(openApi, COLLAB_DOWNLOAD_SESSION_PATH, "post", "createCollaborationFileDeliveryDownloadSession");
        setOperationId(openApi, COLLAB_DOWNLOAD_DECISION_PATH, "post", "decideCollaborationFileDownload");
        setOperationId(openApi, COLLAB_REVISION_DOWNLOAD_DECISION_PATH, "post", "decideCollaborationFileRevisionDownload");
        setOperationId(openApi, MOBILE_SHARES_PATH, "post", "createMobileFileShare");
        setOperationId(openApi, MOBILE_SHARE_RESOLVE_PATH, "post", "resolveMobileFileShare");
        setOperationId(openApi, MOBILE_SHARES_PATH, "get", "listMobileFileShares");
        setOperationId(openApi, MOBILE_SHARE_PATH, "get", "readMobileFileShare");
        setOperationId(openApi, MOBILE_SHARE_REVOKE_PATH, "post", "revokeMobileFileShare");
        setOperationId(openApi, MOBILE_SHARE_RENEW_PATH, "post", "renewMobileFileShare");
        setOperationId(
            openApi,
            MOBILE_SHARE_RETRY_PREPARATION_PATH,
            "post",
            "retryMobileFileSharePreparation"
        );
        setOperationId(openApi, PUBLIC_SHARE_PATH, "get", "readPublicFileShare");
        setOperationId(openApi, PUBLIC_ACCESS_PATH, "post", "createPublicFileShareAccessSession");
        setOperationId(openApi, PUBLIC_DOWNLOAD_PATH, "post", "createPublicFileShareDownloadSession");
        setOperationId(
            openApi, PUBLIC_DOWNLOAD_RECEIPT_PATH, "post", "recordPublicFileShareDownloadSuccess"
        );
    }

    private static ObjectSchema preparationSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("preparationId", string());
        schema.addProperty("projectId", string());
        schema.addProperty("fileId", string());
        schema.addProperty("revisionId", string());
        schema.addProperty("checksum", string());
        schema.addProperty("state", ref("FileDeliveryPreparationState"));
        schema.addProperty("cacheHit", new BooleanSchema());
        schema.addProperty("uploadedBytes", integer64());
        schema.addProperty("totalBytes", integer64());
        schema.addProperty("progressPercent", integer32().nullable(true));
        schema.addProperty("errorCode", nullableRef("FileDeliveryErrorCode"));
        schema.addProperty("createdAt", string());
        schema.addProperty("updatedAt", string());
        required(schema, "preparationId", "projectId", "fileId", "revisionId", "checksum", "state",
            "cacheHit", "uploadedBytes", "totalBytes", "progressPercent", "errorCode", "createdAt", "updatedAt");
        return schema;
    }

    private static ObjectSchema shareCreateRequestSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("revisionId", string());
        schema.addProperty("checksum", string());
        schema.addProperty("expiresInDays", integer32());
        schema.addProperty("maxDownloads", integer32());
        required(schema, "revisionId", "checksum", "expiresInDays", "maxDownloads");
        return schema;
    }

    private static ObjectSchema shareRenewRequestSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("expiresInDays", integer32());
        schema.addProperty("maxDownloads", integer32());
        required(schema, "expiresInDays", "maxDownloads");
        return schema;
    }

    private static ObjectSchema shareCreateResultSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("grant", ref("FileDeliveryShareGrant"));
        schema.addProperty("publicUrl", string());
        schema.addProperty("extractCode", string());
        required(schema, "grant", "publicUrl", "extractCode");
        return schema;
    }

    private static ObjectSchema shareResolveResultSchema() {
        ObjectSchema schema = shareCreateResultSchema();
        schema.addProperty("reused", new BooleanSchema());
        required(schema, "grant", "publicUrl", "extractCode", "reused");
        return schema;
    }

    private static ObjectSchema shareGrantSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("shareId", string());
        schema.addProperty("projectId", string());
        schema.addProperty("fileId", string());
        schema.addProperty("revisionId", string());
        schema.addProperty("checksum", string());
        schema.addProperty("fileName", string());
        schema.addProperty("sizeBytes", integer64());
        schema.addProperty("mimeType", string().nullable(true));
        schema.addProperty("expiresAt", string().nullable(true));
        schema.addProperty("maxDownloads", integer32());
        schema.addProperty("usedDownloads", integer32());
        schema.addProperty("state", ref("FileDeliveryShareState"));
        schema.addProperty("cacheState", ref("FileDeliveryCacheState"));
        schema.addProperty("createdAt", string());
        required(schema, "shareId", "projectId", "fileId", "revisionId", "checksum", "fileName", "sizeBytes",
            "mimeType", "expiresAt", "maxDownloads", "usedDownloads", "state", "cacheState", "createdAt");
        return schema;
    }

    private static ObjectSchema shareAccessSessionSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("accessSessionId", string());
        schema.addProperty("shareId", string());
        schema.addProperty("fileName", string());
        schema.addProperty("sizeBytes", integer64());
        schema.addProperty("mimeType", string().nullable(true));
        schema.addProperty("expiresAt", string().nullable(true));
        required(schema, "accessSessionId", "shareId", "fileName", "sizeBytes", "mimeType", "expiresAt");
        return schema;
    }

    private static ObjectSchema shareAccessRequestSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("extractCode", string());
        required(schema, "extractCode");
        return schema;
    }

    private static ObjectSchema publicShareSummarySchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("shareId", string());
        schema.addProperty("fileName", string());
        schema.addProperty("sizeBytes", integer64());
        schema.addProperty("mimeType", string().nullable(true));
        schema.addProperty("expiresAt", string());
        schema.addProperty("remainingDownloads", integer32());
        schema.addProperty("state", ref("FileDeliveryShareState"));
        schema.addProperty("codeRequired", new BooleanSchema());
        schema.addProperty("cacheState", ref("FileDeliveryCacheState"));
        schema.addProperty("uploadedBytes", integer64());
        schema.addProperty("totalBytes", integer64());
        schema.addProperty("progressPercent", integer32().nullable(true));
        schema.addProperty("lastProgressAt", string().nullable(true));
        schema.addProperty("activatedAt", string().nullable(true));
        required(schema, "shareId", "fileName", "sizeBytes", "mimeType", "expiresAt",
            "remainingDownloads", "state", "codeRequired", "cacheState",
            "uploadedBytes", "totalBytes", "progressPercent", "lastProgressAt",
            "activatedAt");
        return schema;
    }

    private static ObjectSchema shareDownloadSessionSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("downloadSessionId", string());
        schema.addProperty("shareId", string());
        schema.addProperty("downloadUrl", string());
        schema.addProperty("expiresAt", string());
        schema.addProperty("rangeSupported", new BooleanSchema());
        schema.addProperty("countedDownload", new BooleanSchema());
        schema.addProperty("remainingDownloads", integer32());
        required(schema, "downloadSessionId", "shareId", "downloadUrl", "expiresAt", "rangeSupported",
            "countedDownload", "remainingDownloads");
        return schema;
    }

    private static ObjectSchema shareDownloadReceiptRequestSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("successfulBytes", integer64());
        required(schema, "successfulBytes");
        return schema;
    }

    private static ObjectSchema shareDownloadReceiptSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("newlyCounted", new BooleanSchema());
        schema.addProperty("remainingDownloads", integer32());
        required(schema, "newlyCounted", "remainingDownloads");
        return schema;
    }

    private static ObjectSchema authenticatedDownloadSessionSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("downloadSessionId", string());
        schema.addProperty("projectId", string());
        schema.addProperty("fileId", string());
        schema.addProperty("revisionId", string());
        schema.addProperty("checksum", string());
        schema.addProperty("downloadUrl", string());
        schema.addProperty("expiresAt", string());
        schema.addProperty("rangeSupported", new BooleanSchema());
        schema.addProperty("cacheHit", new BooleanSchema());
        schema.addProperty("sourceClient", string());
        schema.addProperty("newlyIssued", new BooleanSchema());
        required(schema, "downloadSessionId", "projectId", "fileId", "revisionId",
            "checksum", "downloadUrl", "expiresAt", "rangeSupported", "cacheHit",
            "sourceClient", "newlyIssued");
        return schema;
    }

    private static ObjectSchema unifiedDownloadDecisionSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", string());
        schema.addProperty("fileId", string());
        schema.addProperty("revisionId", string());
        schema.addProperty("checksum", string());
        schema.addProperty("mode", ref("FileDeliveryDownloadMode"));
        schema.addProperty("downloadUrl", string());
        schema.addProperty("expiresAt", string());
        schema.addProperty("rangeSupported", new BooleanSchema());
        schema.addProperty("cachePreparationId", string().nullable(true));
        schema.addProperty("cacheState", nullableRef("FileDeliveryCacheState"));
        schema.addProperty("message", string());
        required(schema, "projectId", "fileId", "revisionId", "checksum", "mode",
            "downloadUrl", "expiresAt", "rangeSupported", "cachePreparationId",
            "cacheState", "message");
        return schema;
    }

    private static ObjectSchema cacheUsageSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("hardLimitBytes", integer64());
        schema.addProperty("cleanupTriggerBytes", integer64());
        schema.addProperty("cleanupTargetBytes", integer64());
        schema.addProperty("usedBytes", integer64());
        schema.addProperty("protectedBytes", integer64());
        schema.addProperty("evictableBytes", integer64());
        schema.addProperty("queuedBytes", integer64());
        required(schema, "hardLimitBytes", "cleanupTriggerBytes", "cleanupTargetBytes", "usedBytes",
            "protectedBytes", "evictableBytes", "queuedBytes");
        return schema;
    }

    private static ObjectSchema notificationSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("notificationId", string());
        schema.addProperty("preparationId", string());
        schema.addProperty("shareId", string().nullable(true));
        schema.addProperty("state", ref("FileDeliveryPreparationState"));
        schema.addProperty("errorCode", nullableRef("FileDeliveryErrorCode"));
        schema.addProperty("read", new BooleanSchema());
        schema.addProperty("createdAt", string());
        required(schema, "notificationId", "preparationId", "shareId", "state", "errorCode", "read", "createdAt");
        return schema;
    }

    private static StringSchema string() {
        return new StringSchema();
    }

    private static IntegerSchema integer32() {
        return new IntegerSchema().format("int32");
    }

    private static IntegerSchema integer64() {
        return new IntegerSchema().format("int64");
    }

    private static Schema<?> ref(String name) {
        return new Schema<>().$ref("#/components/schemas/" + name);
    }

    private static Schema<?> nullableRef(String name) {
        return new ComposedSchema()
            .addOneOfItem(ref(name))
            .nullable(true);
    }

    private static void required(ObjectSchema schema, String... names) {
        schema.setRequired(List.of(names));
    }

    private static void addEnum(Components components, String name, Enum<?>[] values) {
        components.addSchemas(name, new StringSchema()._enum(
            Arrays.stream(values).map(Enum::name).toList()
        ));
    }

    private static void setOperationId(OpenAPI openApi, String path, String method, String operationId) {
        if (openApi.getPaths() == null) {
            return;
        }
        PathItem item = openApi.getPaths().get(path);
        if (item == null) {
            return;
        }
        Operation operation = "get".equals(method) ? item.getGet() : item.getPost();
        if (operation != null) {
            operation.setOperationId(operationId);
        }
    }
}
