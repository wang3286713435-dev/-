package com.zhuoyu.delivery;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.*;
import io.swagger.v3.oas.models.parameters.*;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(prefix = "delivery.storage.nas-copy-cleanup", name = "enabled", havingValue = "true")
public class NasCopyCleanupContractOpenApiConfiguration {
    private static final String BASE = "/api/data-steward/storage-copy-cleanup";
    private static final String UUID = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    @Bean OpenApiCustomizer nasCopyCleanupContractOpenApiCustomizer() {
        return NasCopyCleanupContractOpenApiConfiguration::customize;
    }

    static void customize(OpenAPI api) {
        if (api.getComponents() == null) api.setComponents(new Components());
        if (api.getComponents().getSchemas() == null) api.getComponents().setSchemas(new LinkedHashMap<>());
        var schemas = api.getComponents();
        var plan = new ObjectSchema();
        plan.addProperty("projectId", integer(1));
        plan.addProperty("storageObjectIds", new ArraySchema().items(integer(1)).minItems(1).maxItems(100).uniqueItems(true));
        plan.addProperty("cutoffAt", new DateTimeSchema());
        plan.addProperty("maxDeleteBytes", integer(1));
        schemas.addSchemas("NasCopyCleanupPlanRequest", required(plan));
        var command = new ObjectSchema();
        command.addProperty("manifestSha256", digest());
        command.addProperty("expectedRowVersion", integer(0));
        command.addProperty("limit", integer(1).maximum(BigDecimal.TEN));
        schemas.addSchemas("NasCopyCleanupCommandRequest", required(command));
        var pause = new ObjectSchema();
        pause.addProperty("manifestSha256", digest());
        pause.addProperty("expectedRowVersion", integer(0));
        schemas.addSchemas("NasCopyCleanupPauseRequest", required(pause));
        var item = new ObjectSchema();
        item.addProperty("itemHandle", handle("nci"));
        item.addProperty("sequence", integer(1));
        item.addProperty("status", enumeration("READY", "RETAINED", "DELETE_REQUESTED", "OUTCOME_UNKNOWN", "ABSENT_CONFIRMED", "FAILED"));
        item.addProperty("reasonCode", new StringSchema().pattern("NAS_COPY_[A-Z_]{1,71}").nullable(true));
        item.addProperty("sizeBytes", integer(0).nullable(true));
        item.addProperty("rowVersion", integer(1));
        schemas.addSchemas("NasCopyCleanupPlanItem", required(item));
        var summary = new ObjectSchema();
        summary.addProperty("planHandle", handle("ncp"));
        summary.addProperty("status", planState());
        summary.addProperty("manifestSha256", digest());
        summary.addProperty("rowVersion", integer(1));
        summary.addProperty("cutoffAt", new DateTimeSchema());
        summary.addProperty("expiresAt", new DateTimeSchema());
        summary.addProperty("expired", new BooleanSchema());
        summary.addProperty("maxDeleteBytes", integer(1));
        var counts = new ObjectSchema();
        for (String state : List.of("READY", "RETAINED", "DELETE_REQUESTED", "OUTCOME_UNKNOWN", "ABSENT_CONFIRMED", "FAILED"))
            counts.addProperty(state, integer(0));
        schemas.addSchemas("NasCopyCleanupItemCounts", required(counts));
        summary.addProperty("itemCounts", ref("NasCopyCleanupItemCounts"));
        schemas.addSchemas("NasCopyCleanupPlanSummary", required(summary));
        var result = new ObjectSchema();
        result.addProperty("planHandle", handle("ncp"));
        result.addProperty("outcome", enumeration("READ_BACK_CONFIRMED", "RELOAD_REQUIRED"));
        result.addProperty("summary", nullableRef("NasCopyCleanupPlanSummary"));
        result.addProperty("items", new ArraySchema().items(ref("NasCopyCleanupPlanItem")));
        schemas.addSchemas("NasCopyCleanupPlanResult", required(result));
        var receipt = new ObjectSchema();
        receipt.addProperty("planHandle", handle("ncp"));
        receipt.addProperty("planStatus", planState());
        receipt.addProperty("rowVersion", integer(1));
        for (String name : List.of("readyItems", "retainedItems", "absentItems", "uncertainItems", "failedItems"))
            receipt.addProperty(name, integer(0).nullable(true));
        schemas.addSchemas("NasCopyCleanupCommandReceipt", required(receipt));
        var executed = new ObjectSchema();
        executed.addProperty("planHandle", handle("ncp"));
        executed.addProperty("outcome", enumeration("PERSISTED", "RELOAD_REQUIRED"));
        executed.addProperty("operation", enumeration("EXECUTE", "PAUSE", "RETRY").nullable(true));
        executed.addProperty("status", enumeration("RECEIVED", "RUNNING", "COMPLETED", "FAILED").nullable(true));
        executed.addProperty("receipt", nullableRef("NasCopyCleanupCommandReceipt"));
        schemas.addSchemas("NasCopyCleanupCommandResult", required(executed));

        operation(api, "/plans", "prepareNasCopyCleanupPlan", "NasCopyCleanupPlanRequest", "NasCopyCleanupPlanResult");
        operation(api, "/plans/{planHandle}", "getNasCopyCleanupPlan", null, "NasCopyCleanupPlanResult");
        operation(api, "/plans/{planHandle}:execute", "executeNasCopyCleanupPlan", "NasCopyCleanupCommandRequest", "NasCopyCleanupCommandResult");
        operation(api, "/plans/{planHandle}:pause", "pauseNasCopyCleanupPlan", "NasCopyCleanupPauseRequest", "NasCopyCleanupCommandResult");
        operation(api, "/plans/{planHandle}:retry", "retryNasCopyCleanupPlan", "NasCopyCleanupCommandRequest", "NasCopyCleanupCommandResult");
    }

    private static void operation(OpenAPI api, String suffix, String id, String request, String result) {
        if (api.getPaths() == null || api.getPaths().get(BASE + suffix) == null) return;
        var path = api.getPaths().get(BASE + suffix);
        Operation op = request == null ? path.getGet() : path.getPost();
        if (op == null) return;
        op.setOperationId(id);
        var parameters = new ArrayList<Parameter>();
        if (suffix.contains("{planHandle}")) parameters.add(new PathParameter().name("planHandle").required(true).schema(handle("ncp")));
        if (request != null) {
            parameters.add(new HeaderParameter().name("Idempotency-Key").required(true)
                .schema(new StringSchema().minLength(1).maxLength(128).pattern("[!-~]{1,128}")));
            op.setRequestBody(new RequestBody().required(true).content(json(ref(request))));
        } else {
            parameters.add(new QueryParameter().name("afterSequence").required(false)
                .schema(integer(1).maximum(new BigDecimal("4294967295"))));
            parameters.add(new QueryParameter().name("limit").required(false)
                .schema(integer(1).maximum(new BigDecimal("100"))._default(50)));
        }
        op.setParameters(parameters);
        if (op.getResponses() == null) op.setResponses(new ApiResponses());
        op.getResponses().addApiResponse("200", response(envelope(ref(result)), "Current authorized safe receipt"));
        for (String code : List.of("400", "401", "403", "409", "500", "503"))
            op.getResponses().addApiResponse(code, response(envelope(new Schema<>().nullable(true)), "Closed failure; no physical locator"));
    }

    private static ApiResponse response(Schema<?> schema, String description) {
        return new ApiResponse().description(description).content(json(schema)).addHeaderObject("Cache-Control",
            new Header().schema(new StringSchema()._default("no-store, private")));
    }
    private static Content json(Schema<?> schema) { return new Content().addMediaType("application/json", new MediaType().schema(schema)); }
    private static ObjectSchema envelope(Schema<?> data) {
        var response = new ObjectSchema();
        response.addProperty("code", new StringSchema());
        response.addProperty("message", new StringSchema());
        response.addProperty("data", data);
        response.addProperty("traceId", new StringSchema().nullable(true));
        response.addProperty("timestamp", new DateTimeSchema());
        return required(response);
    }
    private static ObjectSchema required(ObjectSchema value) { value.setRequired(new ArrayList<>(value.getProperties().keySet())); return value; }
    private static Schema<?> integer(long min) { return new IntegerSchema().format("int64").minimum(BigDecimal.valueOf(min)); }
    private static Schema<?> digest() { return new StringSchema().pattern("[a-f0-9]{64}"); }
    private static Schema<?> handle(String prefix) { return new StringSchema().pattern(prefix + "_" + UUID); }
    private static StringSchema enumeration(String... values) { return new StringSchema()._enum(List.of(values)); }
    private static StringSchema planState() { return enumeration("DRAFT", "RUNNING", "PAUSING", "PAUSED", "COMPLETED", "COMPLETED_WITH_ISSUES"); }
    private static Schema<?> ref(String name) { return new Schema<>().$ref("#/components/schemas/" + name); }
    private static Schema<?> nullableRef(String name) { return new ComposedSchema().addAllOfItem(ref(name)).nullable(true); }
}
