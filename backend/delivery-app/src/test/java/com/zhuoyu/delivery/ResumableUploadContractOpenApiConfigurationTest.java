package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Schema;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResumableUploadContractOpenApiConfigurationTest {

    @Test
    void publishes_opaque_resumable_upload_contract_without_storage_locations() {
        Components components = new Components();
        OpenAPI openApi = new OpenAPI().components(components);

        ResumableUploadContractOpenApiConfiguration.customize(openApi);

        assertThat(components.getSchemas().get("ResumableUploadState").getEnum()).containsExactly(
            "PREPARED", "UPLOADING", "RETRYING", "PAUSED", "VERIFYING", "SCANNING",
            "COMMITTING", "WAITING_FOR_CONFLICT", "AVAILABLE", "SKIPPED", "FAILED",
            "CANCELLED", "EXPIRED"
        );
        assertThat(components.getSchemas().get("ResumableUploadConflictAction").getEnum())
            .containsExactly("OVERWRITE", "SKIP");
        assertThat(components.getSchemas().get("ResumableUploadErrorCode").getEnum()).containsExactly(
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
        );

        Schema<?> session = components.getSchemas().get("ResumableUploadSession");
        assertThat(session.getRequired()).containsExactlyInAnyOrder("sessionId", "projectId", "state", "expiresAt", "entries");
        assertThat(session.getProperties().keySet()).doesNotContain(
            "entryId", "storageObjectId", "bucket", "objectKey", "nasPath", "storageUri"
        );
        Schema<?> entry = components.getSchemas().get("ResumableUploadEntry");
        assertThat(entry.getProperties().keySet()).containsExactlyInAnyOrder(
            "entryOrdinal", "targetDirectoryId", "requestedRelativePath", "originalName", "contentType",
            "sizeBytes", "chunkSizeBytes", "partCount", "receivedPartNumbers", "state"
        );
        assertThat(entry.getProperties().keySet()).doesNotContain("entryId", "checksum", "objectKey");
    }

    @Test
    void freezes_shared_upload_operation_ids() {
        OpenAPI openApi = new OpenAPI()
            .components(new Components())
            .paths(new Paths()
                .addPathItem("/api/data-steward/projects/{projectId}/uploads", new PathItem()
                    .post(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/{sessionId}", new PathItem()
                    .get(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/upload-targets:resolve", new PathItem()
                    .post(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}", new PathItem()
                    .put(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:finalize", new PathItem()
                    .post(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:conflict", new PathItem()
                    .post(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/{sessionId}:pause", new PathItem()
                    .post(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/{sessionId}:resume", new PathItem()
                    .post(new Operation()))
                .addPathItem("/api/data-steward/projects/{projectId}/uploads/{sessionId}:cancel", new PathItem()
                    .post(new Operation())));

        ResumableUploadContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads").getPost().getOperationId())
            .isEqualTo("createResumableUploadSession");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/{sessionId}").getGet().getOperationId())
            .isEqualTo("readResumableUploadSession");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/upload-targets:resolve").getPost().getOperationId())
            .isEqualTo("resolveResumableUploadTarget");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}").getPut().getOperationId())
            .isEqualTo("uploadResumableUploadPart");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:finalize").getPost().getOperationId())
            .isEqualTo("finalizeResumableUploadEntry");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/{sessionId}/entries/{entryOrdinal}:conflict").getPost().getOperationId())
            .isEqualTo("resolveResumableUploadConflict");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/{sessionId}:pause").getPost().getOperationId())
            .isEqualTo("pauseResumableUploadSession");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/{sessionId}:resume").getPost().getOperationId())
            .isEqualTo("resumeResumableUploadSession");
        assertThat(openApi.getPaths().get("/api/data-steward/projects/{projectId}/uploads/{sessionId}:cancel").getPost().getOperationId())
            .isEqualTo("cancelResumableUploadSession");
    }
}
