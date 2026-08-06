package com.zhuoyu.delivery;

import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryRoutes;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.DateSchema;
import io.swagger.v3.oas.models.media.DateTimeSchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ProjectContractQueryOpenApiConfiguration {

    private static final String PROFILE = "ProjectContractProfile";
    private static final String PROFILE_RESPONSE = "ApiResponseProjectContractProfile";

    @Bean
    OpenApiCustomizer projectContractQueryOpenApiCustomizer() {
        return ProjectContractQueryOpenApiConfiguration::customize;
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
        if (openApi.getPaths() == null) {
            openApi.setPaths(new Paths());
        }

        components.addSchemas(
            "ProjectContractPaymentStatus",
            new StringSchema()._enum(List.of("UNSET", "NOT_STARTED", "PARTIAL", "COMPLETED", "OVERDUE"))
        );
        components.addSchemas(
            "ProjectContractAction",
            new StringSchema()._enum(
                java.util.Arrays.stream(ProjectContractQueryDtos.ProjectContractAction.values())
                    .map(Enum::name)
                    .toList()
            )
        );
        components.addSchemas("ProjectContractStage", stageSchema());
        components.addSchemas("ProjectContractLegacySummary", legacySummarySchema());
        components.addSchemas(PROFILE, profileSchema());
        components.addSchemas(PROFILE_RESPONSE, profileResponseSchema());

        ensureGet(openApi, ProjectContractQueryRoutes.DATA_HUB, "getDataHubProjectContractProfile");
        ensureGet(openApi, ProjectContractQueryRoutes.COLLABORATION, "getCollaborationProjectContractProfile");
        ensureGet(openApi, ProjectContractQueryRoutes.MOBILE, "getMobileProjectContractProfile");
    }

    private static ObjectSchema stageSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("stageNo", new IntegerSchema().format("int32"));
        schema.addProperty("stageName", new StringSchema());
        schema.addProperty("plannedPercent", decimal(true));
        schema.addProperty("receivedPercent", decimal(true));
        schema.addProperty("plannedAmount", decimal(true));
        schema.addProperty("receivedAmount", decimal(true));
        schema.addProperty("outstandingAmount", decimal(true));
        schema.addProperty("rowVersion", new IntegerSchema().format("int64"));
        schema.setRequired(List.of(
            "stageNo", "stageName", "plannedPercent", "receivedPercent", "plannedAmount",
            "receivedAmount", "outstandingAmount", "rowVersion"
        ));
        return schema;
    }

    private static ObjectSchema legacySummarySchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("contractAmount", decimal(true));
        schema.addProperty("receivedAmount", decimal(true));
        schema.addProperty("paymentProgressPercent", decimal(true));
        schema.addProperty("requiresAllocation", new BooleanSchema());
        schema.setRequired(List.of(
            "contractAmount", "receivedAmount", "paymentProgressPercent", "requiresAllocation"
        ));
        return schema;
    }

    private static ObjectSchema profileSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty(
            "contractVersion",
            new StringSchema()._enum(List.of(ProjectContractQueryDtos.CONTRACT_VERSION))
        );
        schema.addProperty("projectId", new IntegerSchema().format("int64"));
        schema.addProperty("projectCode", new StringSchema());
        schema.addProperty("projectName", new StringSchema());
        schema.addProperty("contractClientName", new StringSchema().nullable(true));
        schema.addProperty("contractAmount", decimal(true));
        schema.addProperty("receivedAmount", decimal(false));
        schema.addProperty("outstandingAmount", decimal(true));
        schema.addProperty("paymentProgressPercent", decimal(false));
        schema.addProperty(
            "paymentStatus",
            new Schema<>().$ref("#/components/schemas/ProjectContractPaymentStatus")
        );
        schema.addProperty("expectedPaymentDate", new DateSchema().nullable(true));
        schema.addProperty("paymentReminderLeadDays", new IntegerSchema().format("int32"));
        schema.addProperty("businessRemark", new StringSchema().nullable(true));
        schema.addProperty(
            "stages",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/ProjectContractStage"))
        );
        schema.addProperty("nextIncompleteStageNo", new IntegerSchema().format("int32").nullable(true));
        schema.addProperty("nextIncompleteStageName", new StringSchema().nullable(true));
        schema.addProperty(
            "legacySummary",
            new ComposedSchema()
                .addAllOfItem(new Schema<>().$ref("#/components/schemas/ProjectContractLegacySummary"))
                .nullable(true)
        );
        schema.addProperty("editable", new BooleanSchema());
        schema.addProperty(
            "availableActions",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/ProjectContractAction"))
        );
        schema.addProperty("rowVersion", new IntegerSchema().format("int64"));
        schema.setRequired(List.of(
            "contractVersion", "projectId", "projectCode", "projectName", "contractClientName",
            "contractAmount", "receivedAmount", "outstandingAmount", "paymentProgressPercent",
            "paymentStatus", "expectedPaymentDate", "paymentReminderLeadDays", "businessRemark",
            "stages", "nextIncompleteStageNo", "nextIncompleteStageName", "legacySummary",
            "editable", "availableActions", "rowVersion"
        ));
        return schema;
    }

    private static ObjectSchema profileResponseSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("code", new StringSchema());
        schema.addProperty("message", new StringSchema());
        schema.addProperty("data", new Schema<>().$ref("#/components/schemas/" + PROFILE));
        schema.addProperty("traceId", new StringSchema());
        schema.addProperty("timestamp", new DateTimeSchema());
        schema.setRequired(List.of("code", "message", "data", "traceId", "timestamp"));
        return schema;
    }

    private static NumberSchema decimal(boolean nullable) {
        NumberSchema schema = new NumberSchema();
        schema.setFormat("decimal");
        schema.setNullable(nullable);
        return schema;
    }

    private static void ensureGet(OpenAPI openApi, String path, String operationId) {
        PathItem item = openApi.getPaths().get(path);
        if (item == null) {
            item = new PathItem();
            openApi.getPaths().addPathItem(path, item);
        }
        Operation operation = item.getGet();
        if (operation == null) {
            operation = new Operation();
            item.setGet(operation);
        }
        operation.setOperationId(operationId);
        if (operation.getParameters() == null
            || operation.getParameters().stream().noneMatch(parameter -> "projectId".equals(parameter.getName()))) {
            operation.addParametersItem(new Parameter()
                .name("projectId")
                .in("path")
                .required(true)
                .schema(new IntegerSchema().format("int64")));
        }
        ApiResponses responses = operation.getResponses();
        if (responses == null) {
            responses = new ApiResponses();
            operation.setResponses(responses);
        }
        responses.addApiResponse("200", response("Project contract profile", PROFILE_RESPONSE));
        responses.addApiResponse("401", response("Session expired", "ApiResponse"));
        responses.addApiResponse("403", response("Project contract access forbidden", "ApiResponse"));
        responses.addApiResponse("404", response("Project contract not found", "ApiResponse"));
    }

    private static ApiResponse response(String description, String schemaName) {
        return new ApiResponse()
            .description(description)
            .content(new Content().addMediaType(
                "application/json",
                new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + schemaName))
            ));
    }
}
