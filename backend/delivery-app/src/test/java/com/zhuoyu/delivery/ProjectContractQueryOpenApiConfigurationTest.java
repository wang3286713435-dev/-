package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryRoutes;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProjectContractQueryOpenApiConfigurationTest {

    @Test
    void publishes_one_nullable_contract_schema_for_all_three_read_routes() {
        OpenAPI openApi = new OpenAPI().components(new Components());

        ProjectContractQueryOpenApiConfiguration.customize(openApi);

        Schema<?> profile = openApi.getComponents().getSchemas().get("ProjectContractProfile");
        assertThat(profile).isNotNull();
        assertThat(profile.getRequired()).containsExactlyInAnyOrder(
            "contractVersion",
            "projectId",
            "projectCode",
            "projectName",
            "contractClientName",
            "contractAmount",
            "receivedAmount",
            "outstandingAmount",
            "paymentProgressPercent",
            "paymentStatus",
            "expectedPaymentDate",
            "paymentReminderLeadDays",
            "businessRemark",
            "stages",
            "nextIncompleteStageNo",
            "nextIncompleteStageName",
            "legacySummary",
            "editable",
            "availableActions",
            "rowVersion"
        );
        Map<String, Schema> fields = profile.getProperties();
        assertThat(fields.get("contractClientName").getNullable()).isTrue();
        assertThat(fields.get("contractAmount").getNullable()).isTrue();
        assertThat(fields.get("outstandingAmount").getNullable()).isTrue();
        assertThat(fields.get("businessRemark").getNullable()).isTrue();
        assertThat(fields.get("legacySummary").getNullable()).isTrue();
        assertThat(fields.get("legacySummary").getAllOf()).hasSize(1);
        assertThat(((Schema<?>) fields.get("legacySummary").getAllOf().getFirst()).get$ref())
            .isEqualTo("#/components/schemas/ProjectContractLegacySummary");

        Schema<?> stage = openApi.getComponents().getSchemas().get("ProjectContractStage");
        assertThat(stage).isNotNull();
        assertThat(((Schema<?>) stage.getProperties().get("plannedPercent")).getNullable()).isTrue();
        assertThat(((Schema<?>) stage.getProperties().get("plannedAmount")).getNullable()).isTrue();

        assertThat(openApi.getPaths().get(ProjectContractQueryRoutes.DATA_HUB).getGet().getOperationId())
            .isEqualTo("getDataHubProjectContractProfile");
        assertThat(openApi.getPaths().get(ProjectContractQueryRoutes.COLLABORATION).getGet().getOperationId())
            .isEqualTo("getCollaborationProjectContractProfile");
        assertThat(openApi.getPaths().get(ProjectContractQueryRoutes.MOBILE).getGet().getOperationId())
            .isEqualTo("getMobileProjectContractProfile");
    }
}
