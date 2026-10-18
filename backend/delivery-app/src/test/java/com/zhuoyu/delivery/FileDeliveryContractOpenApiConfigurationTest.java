package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.Test;

class FileDeliveryContractOpenApiConfigurationTest {

    @Test
    void publishes_provider_neutral_delivery_schemas() {
        OpenAPI openApi = new OpenAPI().components(new Components());

        FileDeliveryContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getComponents().getSchemas()).containsKeys(
            "FileDeliveryPreparationState",
            "FileDeliveryCacheState",
            "FileDeliveryDownloadMode",
            "FileDeliveryShareState",
            "FileDeliveryErrorCode",
            "FileDeliveryPreparation",
            "FileDeliveryShareCreateRequest",
            "FileDeliveryShareRenewRequest",
            "FileDeliveryShareCreateResult",
            "FileDeliveryShareResolveResult",
            "FileDeliveryShareGrant",
            "FileDeliveryShareAccessRequest",
            "FileDeliveryPublicShareSummary",
            "FileDeliveryShareAccessSession",
            "FileDeliveryShareDownloadSession",
            "FileDeliveryShareDownloadReceiptRequest",
            "FileDeliveryShareDownloadReceipt",
            "FileDeliveryAuthenticatedDownloadSession",
            "FileDeliveryUnifiedDownloadDecision",
            "FileDeliveryCacheUsageSummary",
            "FileDeliveryNotification"
        );
        assertThat(openApi.getComponents().getSchemas()
            .get("FileDeliveryErrorCode").getEnum())
            .containsExactly(
                "SOURCE_NOT_OBJECTIFIED",
                "SOURCE_VERSION_CHANGED",
                "PROJECT_ACCESS_REVOKED",
                "FILE_ACTION_FORBIDDEN",
                "SOURCE_RECYCLED",
                "CACHE_QUOTA_WAITING",
                "CACHE_UPLOAD_FAILED",
                "CACHE_CHECKSUM_MISMATCH",
                "SHARE_CODE_INVALID",
                "SHARE_RATE_LIMITED",
                "SHARE_EXPIRED",
                "SHARE_REVOKED",
                "SHARE_DOWNLOADS_EXHAUSTED",
                "SHARE_SOURCE_INVALID",
                "SHARE_ACCESS_SESSION_INVALID",
                "SHARE_DOWNLOAD_SESSION_INVALID",
                "FILE_DELIVERY_IDEMPOTENCY_KEY_INVALID",
                "FILE_DELIVERY_CACHE_NOT_READY",
                "FILE_DELIVERY_PREPARATION_RETRY_FORBIDDEN",
                "FILE_DELIVERY_DOWNLOAD_SESSION_INVALID",
                "FILE_SHARE_CONFIGURATION_ERROR",
                "COS_TEMPORARILY_UNAVAILABLE"
            );
        Schema<?> preparationErrorCode = (Schema<?>) openApi.getComponents().getSchemas()
            .get("FileDeliveryPreparation").getProperties().get("errorCode");
        assertThat(preparationErrorCode.getNullable()).isTrue();
        assertThat(preparationErrorCode.getOneOf()).singleElement()
            .extracting(schema -> schema.get$ref())
            .isEqualTo("#/components/schemas/FileDeliveryErrorCode");
    }

    @Test
    void freezes_separate_datahub_mobile_and_public_operation_ids() {
        OpenAPI openApi = new OpenAPI().paths(new Paths()
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.DATAHUB_PREPARATIONS_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.MOBILE_PREPARATIONS_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.DATAHUB_DOWNLOAD_SESSION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.MOBILE_DOWNLOAD_SESSION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.MOBILE_SHARE_RESOLVE_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.MOBILE_SHARE_RETRY_PREPARATION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.COLLAB_DOWNLOAD_SESSION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.DATAHUB_DOWNLOAD_DECISION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.MOBILE_DOWNLOAD_DECISION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.COLLAB_DOWNLOAD_DECISION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.DATAHUB_REVISION_DOWNLOAD_DECISION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.MOBILE_REVISION_DOWNLOAD_DECISION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.COLLAB_REVISION_DOWNLOAD_DECISION_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.PUBLIC_ACCESS_PATH,
                new PathItem().post(new Operation())
            )
            .addPathItem(
                FileDeliveryContractOpenApiConfiguration.PUBLIC_DOWNLOAD_RECEIPT_PATH,
                new PathItem().post(new Operation())
            ));

        FileDeliveryContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.DATAHUB_PREPARATIONS_PATH)
            .getPost().getOperationId()).isEqualTo("createDataHubFileDeliveryPreparation");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.MOBILE_PREPARATIONS_PATH)
            .getPost().getOperationId()).isEqualTo("createMobileFileDeliveryPreparation");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.DATAHUB_DOWNLOAD_SESSION_PATH)
            .getPost().getOperationId()).isEqualTo("createDataHubFileDeliveryDownloadSession");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.MOBILE_DOWNLOAD_SESSION_PATH)
            .getPost().getOperationId()).isEqualTo("createMobileFileDeliveryDownloadSession");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.MOBILE_SHARE_RESOLVE_PATH)
            .getPost().getOperationId()).isEqualTo("resolveMobileFileShare");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.MOBILE_SHARE_RETRY_PREPARATION_PATH)
            .getPost().getOperationId()).isEqualTo("retryMobileFileSharePreparation");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.COLLAB_DOWNLOAD_SESSION_PATH)
            .getPost().getOperationId()).isEqualTo(
                "createCollaborationFileDeliveryDownloadSession"
            );
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.DATAHUB_DOWNLOAD_DECISION_PATH)
            .getPost().getOperationId()).isEqualTo("decideDataHubFileDownload");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.MOBILE_DOWNLOAD_DECISION_PATH)
            .getPost().getOperationId()).isEqualTo("decideMobileFileDownload");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.COLLAB_DOWNLOAD_DECISION_PATH)
            .getPost().getOperationId()).isEqualTo("decideCollaborationFileDownload");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.DATAHUB_REVISION_DOWNLOAD_DECISION_PATH)
            .getPost().getOperationId()).isEqualTo("decideDataHubFileRevisionDownload");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.MOBILE_REVISION_DOWNLOAD_DECISION_PATH)
            .getPost().getOperationId()).isEqualTo("decideMobileFileRevisionDownload");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.COLLAB_REVISION_DOWNLOAD_DECISION_PATH)
            .getPost().getOperationId()).isEqualTo("decideCollaborationFileRevisionDownload");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.PUBLIC_ACCESS_PATH)
            .getPost().getOperationId()).isEqualTo("createPublicFileShareAccessSession");
        assertThat(openApi.getPaths()
            .get(FileDeliveryContractOpenApiConfiguration.PUBLIC_DOWNLOAD_RECEIPT_PATH)
            .getPost().getOperationId()).isEqualTo("recordPublicFileShareDownloadSuccess");
    }
}
