package com.zhuoyu.delivery;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.DateTimeSchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Publishes the provider-neutral, opaque resumable-upload contract for every client. */
@Configuration
public class ResumableUploadContractOpenApiConfiguration {

    static final String BASE_PATH = "/api/data-steward/projects/{projectId}/uploads";

    @Bean
    OpenApiCustomizer resumableUploadContractOpenApiCustomizer() {
        return ResumableUploadContractOpenApiConfiguration::customize;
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

        addEnum(components, "ResumableUploadState", List.of(
            "PREPARED", "UPLOADING", "RETRYING", "PAUSED", "VERIFYING", "SCANNING",
            "COMMITTING", "WAITING_FOR_CONFLICT", "AVAILABLE", "SKIPPED", "FAILED",
            "CANCELLED", "EXPIRED"
        ));
        addEnum(components, "ResumableUploadConflictAction", List.of("OVERWRITE", "SKIP"));
        addEnum(components, "ResumableUploadErrorCode", List.of(
            "FILE_UPLOAD_PERMISSION_REVOKED",
            "UPLOAD_SESSION_EXPIRED",
            "UPLOAD_SOURCE_CHANGED",
            "UPLOAD_CONFLICT_REQUIRES_DECISION",
            "UPLOAD_PART_CHECKSUM_MISMATCH",
            "UPLOAD_FINAL_VERIFICATION_FAILED",
            "UPLOAD_DESTINATION_UNAVAILABLE",
            "UPLOAD_SCAN_UNAVAILABLE",
            "UPLOAD_SCAN_REJECTED",
            "UPLOAD_BATCH_LIMIT_EXCEEDED",
            "UPLOAD_DIRECTORY_INVALID"
        ));
        components.addSchemas("ResumableUploadPrepareEntry", prepareEntrySchema());
        components.addSchemas("ResumableUploadPrepareRequest", prepareRequestSchema());
        components.addSchemas("ResumableUploadEntry", entrySchema());
        components.addSchemas("ResumableUploadSession", sessionSchema());
        components.addSchemas("ResumableUploadPartReceipt", partReceiptSchema());
        components.addSchemas("ResumableUploadTarget", targetSchema());
        components.addSchemas("ResumableUploadConflictDecision", conflictDecisionSchema());
        freezeOperationIds(openApi);
    }

    private static void freezeOperationIds(OpenAPI openApi) {
        setOperationId(openApi, BASE_PATH, "post", "createResumableUploadSession");
        setOperationId(openApi, BASE_PATH + "/{sessionId}", "get", "readResumableUploadSession");
        setOperationId(openApi, BASE_PATH + "/upload-targets:resolve", "post", "resolveResumableUploadTarget");
        setOperationId(openApi, BASE_PATH + "/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}", "put",
            "uploadResumableUploadPart");
        setOperationId(openApi, BASE_PATH + "/{sessionId}/entries/{entryOrdinal}:finalize", "post",
            "finalizeResumableUploadEntry");
        setOperationId(openApi, BASE_PATH + "/{sessionId}/entries/{entryOrdinal}:conflict", "post",
            "resolveResumableUploadConflict");
        setOperationId(openApi, BASE_PATH + "/{sessionId}:pause", "post", "pauseResumableUploadSession");
        setOperationId(openApi, BASE_PATH + "/{sessionId}:resume", "post", "resumeResumableUploadSession");
        setOperationId(openApi, BASE_PATH + "/{sessionId}:cancel", "post", "cancelResumableUploadSession");
    }

    private static void setOperationId(OpenAPI openApi, String path, String method, String operationId) {
        if (openApi.getPaths() == null) {
            return;
        }
        PathItem pathItem = openApi.getPaths().get(path);
        if (pathItem == null) {
            return;
        }
        Operation operation = switch (method) {
            case "get" -> pathItem.getGet();
            case "put" -> pathItem.getPut();
            default -> pathItem.getPost();
        };
        if (operation != null) {
            operation.setOperationId(operationId);
        }
    }

    private static ObjectSchema prepareEntrySchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("targetDirectoryId", new StringSchema());
        schema.addProperty("requestedRelativePath", new StringSchema().nullable(true));
        schema.addProperty("originalName", new StringSchema());
        schema.addProperty("contentType", new StringSchema().nullable(true));
        schema.addProperty("declaredSizeBytes", integer64());
        schema.addProperty("declaredChecksum", new StringSchema().nullable(true));
        schema.setRequired(List.of("targetDirectoryId", "requestedRelativePath", "originalName", "contentType",
            "declaredSizeBytes", "declaredChecksum"));
        return schema;
    }

    private static ObjectSchema prepareRequestSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("idempotencyKey", new StringSchema());
        schema.addProperty("entries", new ArraySchema().items(ref("ResumableUploadPrepareEntry")));
        schema.setRequired(List.of("idempotencyKey", "entries"));
        return schema;
    }

    private static ObjectSchema entrySchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("entryOrdinal", integer32());
        schema.addProperty("targetDirectoryId", new StringSchema());
        schema.addProperty("requestedRelativePath", new StringSchema().nullable(true));
        schema.addProperty("originalName", new StringSchema());
        schema.addProperty("contentType", new StringSchema().nullable(true));
        schema.addProperty("sizeBytes", integer64());
        schema.addProperty("chunkSizeBytes", integer64());
        schema.addProperty("partCount", integer32());
        schema.addProperty("receivedPartNumbers", new ArraySchema().items(integer32()));
        schema.addProperty("state", ref("ResumableUploadState"));
        schema.setRequired(List.of("entryOrdinal", "targetDirectoryId", "requestedRelativePath", "originalName",
            "contentType", "sizeBytes", "chunkSizeBytes", "partCount", "receivedPartNumbers", "state"));
        return schema;
    }

    private static ObjectSchema sessionSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("sessionId", new StringSchema());
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty("state", ref("ResumableUploadState"));
        schema.addProperty("expiresAt", new DateTimeSchema());
        schema.addProperty("entries", new ArraySchema().items(ref("ResumableUploadEntry")));
        schema.setRequired(List.of("sessionId", "projectId", "state", "expiresAt", "entries"));
        return schema;
    }

    private static ObjectSchema partReceiptSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("partNumber", integer32());
        schema.addProperty("receivedBytes", integer64());
        schema.addProperty("idempotent", new BooleanSchema());
        schema.addProperty("state", ref("ResumableUploadState"));
        schema.setRequired(List.of("partNumber", "receivedBytes", "idempotent", "state"));
        return schema;
    }

    private static ObjectSchema targetSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("targetDirectoryId", new StringSchema());
        schema.setRequired(List.of("targetDirectoryId"));
        return schema;
    }

    private static ObjectSchema conflictDecisionSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("action", ref("ResumableUploadConflictAction"));
        schema.setRequired(List.of("action"));
        return schema;
    }

    private static IntegerSchema integer32() {
        return new IntegerSchema().format("int32");
    }

    private static IntegerSchema integer64() {
        return new IntegerSchema().format("int64");
    }

    private static Schema<?> ref(String schemaName) {
        return new Schema<>().$ref("#/components/schemas/" + schemaName);
    }

    private static void addEnum(Components components, String name, List<String> values) {
        components.addSchemas(name, new StringSchema()._enum(values));
    }
}
