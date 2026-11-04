package com.zhuoyu.delivery;

import com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectCreationKind;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.DateTimeSchema;
import io.swagger.v3.oas.models.media.DateSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class NasInitializationContractOpenApiConfiguration {
    private static final String BASE = "/api/data-steward/nas-initialization";

    @Bean
    OpenApiCustomizer nasInitializationContractOpenApiCustomizer() {
        return NasInitializationContractOpenApiConfiguration::customize;
    }

    static void customize(OpenAPI api) {
        if (api.getComponents() == null) api.setComponents(new Components());
        if (api.getComponents().getSchemas() == null) api.getComponents().setSchemas(new LinkedHashMap<>());
        var components = api.getComponents();
        components.addSchemas("NasInitializationMode", enumeration(NasInitializationMode.values()));
        components.addSchemas("NasInitializationStatus", enumeration(NasInitializationStatus.values()));
        components.addSchemas("NasInitializationPhase", enumeration(NasInitializationPhase.values()));
        components.addSchemas("NasProjectCreationKind", enumeration(NasProjectCreationKind.values()));

        var attributes = new ObjectSchema();
        attributes.addProperty("projectName", new StringSchema().maxLength(255).nullable(true));
        attributes.addProperty("projectProgressPercent", new NumberSchema().minimum(BigDecimal.ZERO)
            .maximum(new BigDecimal("100")).multipleOf(new BigDecimal("0.01")).nullable(true));
        attributes.addProperty("budgetAmount", new NumberSchema().minimum(BigDecimal.ZERO)
            .maximum(new BigDecimal("9999999999999999.99")).multipleOf(new BigDecimal("0.01")).nullable(true));
        attributes.addProperty("currencyCode", new StringSchema().pattern("^[A-Z]{3}$").nullable(true));
        attributes.addProperty("contractClientName", new StringSchema().maxLength(255).nullable(true));
        attributes.addProperty("plannedStartDate", new DateSchema().nullable(true));
        attributes.addProperty("plannedDeliveryDate", new DateSchema().nullable(true));
        components.addSchemas("NasProjectAttributes", attributes);

        var root = new ObjectSchema();
        root.addProperty("projectHandle", handle("nsp"));
        for (String name : List.of("rowVersion", "latestGeneration", "publishedGeneration")) root.addProperty(name, count());
        root.addProperty("ruleVersion", new StringSchema());
        components.addSchemas("NasInitializationRoot", required(root));

        var progress = new ObjectSchema();
        for (String name : List.of("observed", "eligible", "objectified", "verified", "excluded", "waiting", "problem", "observedBytes", "verifiedBytes")) {
            progress.addProperty(name, count());
        }
        progress.addProperty("inventoryComplete", new BooleanSchema());
        for (String name : List.of("totalFiles", "totalBytes", "transferredBytes")) progress.addProperty(name, count().nullable(true));
        components.addSchemas("NasInitializationProgress", required(progress));

        var deferredReason = new ObjectSchema();
        deferredReason.addProperty("reasonCode", new StringSchema()._enum(List.of("CAPACITY_LIMIT", "LARGE_FILE_BUSY", "SOURCE_NOT_STABLE", "RETRY_PENDING")));
        deferredReason.addProperty("files", count());
        deferredReason.addProperty("nextRetryAt", new DateTimeSchema().nullable(true));
        components.addSchemas("NasInitializationDeferredReason", required(deferredReason));
        var capacity = new ObjectSchema();
        capacity.addProperty("configurationKey", new StringSchema()._enum(List.of("delivery.storage.nas-intake.content.max-file-bytes")));
        capacity.addProperty("maxFileBytes", count());
        capacity.addProperty("largestDeferredFileBytes", count());
        components.addSchemas("NasInitializationCapacityDetail", required(capacity));
        var deferred = new ObjectSchema();
        deferred.addProperty("available", new BooleanSchema());
        deferred.addProperty("deferredFiles", count().nullable(true).description("Current run/current scan epoch WAITING files. Null when the bounded summary is unavailable; never infer zero."));
        deferred.addProperty("reasons", new ArraySchema().items(ref("NasInitializationDeferredReason")).maxItems(4));
        deferred.addProperty("nextRetryAt", new DateTimeSchema().nullable(true));
        deferred.addProperty("capacity", new ComposedSchema().addAllOfItem(ref("NasInitializationCapacityDetail")).nullable(true)
            .description("Administrator-only processing limit. Null in employee read-only responses."));
        components.addSchemas("NasInitializationDeferred", required(deferred));

        var run = new ObjectSchema();
        run.addProperty("projectHandle", handle("nsp"));
        run.addProperty("runHandle", handle("nsr"));
        run.addProperty("generation", count());
        run.addProperty("rowVersion", count());
        run.addProperty("mode", ref("NasInitializationMode"));
        run.addProperty("status", ref("NasInitializationStatus"));
        run.addProperty("phase", ref("NasInitializationPhase"));
        run.addProperty("progress", ref("NasInitializationProgress"));
        run.addProperty("updatedAt", new DateTimeSchema());
        run.addProperty("canCancel", new BooleanSchema());
        run.addProperty("canResume", new BooleanSchema());
        run.addProperty("canPause", new BooleanSchema());
        run.addProperty("canRetry", new BooleanSchema());
        run.addProperty("projectNavigationPath", new StringSchema().pattern("^/data-steward/assets/[1-9][0-9]*$").nullable(true));
        required(run);
        run.addProperty("deferred", new ComposedSchema().addAllOfItem(ref("NasInitializationDeferred")).nullable(true));
        components.addSchemas("NasInitializationRun", run);

        var page = new ObjectSchema();
        page.addProperty("items", new ArraySchema().items(ref("NasInitializationRun")));
        page.addProperty("nextBeforeGeneration", count().nullable(true));
        components.addSchemas("NasInitializationRunPage", required(page));

        var current = new ObjectSchema();
        current.addProperty("projectHandle", handle("nsp").nullable(true));
        current.addProperty("currentRun", new ComposedSchema().addAllOfItem(ref("NasInitializationRun")).nullable(true));
        current.addProperty("canInitialize", new BooleanSchema());
        components.addSchemas("NasProjectInitializationCurrent", required(current));

        var summary = new ObjectSchema();
        summary.addProperty("projectId", new IntegerSchema().format("int64").minimum(BigDecimal.ONE));
        summary.addProperty("projectHandle", handle("nsp").nullable(true));
        summary.addProperty("currentRun", new ComposedSchema().addAllOfItem(ref("NasInitializationRun")).nullable(true));
        summary.addProperty("canInitialize", new BooleanSchema());
        components.addSchemas("NasProjectInitializationSummary", required(summary));

        var batch = new ObjectSchema();
        batch.addProperty("items", new ArraySchema().items(ref("NasProjectInitializationSummary")));
        components.addSchemas("NasProjectInitializationBatch", required(batch));
        var batchRequest = new ObjectSchema();
        batchRequest.addProperty("projectIds", new ArraySchema().items(new IntegerSchema().format("int64").minimum(BigDecimal.ONE))
            .minItems(1).maxItems(50).uniqueItems(true));
        components.addSchemas("NasProjectInitializationBatchRequest", required(batchRequest));

        var candidate = new ObjectSchema();
        candidate.addProperty("candidateHandle", handle("nsc"));
        candidate.addProperty("name", new StringSchema());
        candidate.addProperty("identityAvailable", new BooleanSchema());
        components.addSchemas("NasProjectCandidate", required(candidate));
        var discovery = new ObjectSchema();
        discovery.addProperty("scanHandle", handle("nsd"));
        discovery.addProperty("observedAt", new DateTimeSchema());
        discovery.addProperty("excludedEntries", count());
        discovery.addProperty("projects", new ArraySchema().items(ref("NasProjectCandidate")));
        components.addSchemas("NasProjectDiscovery", required(discovery));

        var preflight = new ObjectSchema();
        preflight.addProperty("candidateHandle", handle("nsc"));
        preflight.addProperty("name", new StringSchema());
        preflight.addProperty("disposition", new StringSchema()._enum(List.of("EXISTING_PROJECT", "NEW_PROJECT", "RENAME_REVIEW", "BLOCKED")));
        preflight.addProperty("canInitialize", new BooleanSchema());
        preflight.addProperty("projectHandle", handle("nsp").nullable(true));
        preflight.addProperty("rootRowVersion", count().nullable(true));
        preflight.addProperty("reasonCode", new StringSchema().nullable(true));
        preflight.addProperty("candidateRowVersion", count());
        preflight.addProperty("proofExpiresAt", new DateTimeSchema());
        preflight.addProperty("canCreateProject", new BooleanSchema());
        preflight.addProperty("currentRun", new ComposedSchema().addAllOfItem(ref("NasInitializationRun")).nullable(true));
        components.addSchemas("NasProjectPreflight", required(preflight));

        var start = new ObjectSchema();
        start.addProperty("expectedCandidateRowVersion", count());
        start.addProperty("expectedRootRowVersion", count());
        start.addProperty("mode", ref("NasInitializationMode"));
        start.addProperty("createProject", new BooleanSchema());
        start.addProperty("projectManagerUserId", new IntegerSchema().format("int64").minimum(BigDecimal.ONE).nullable(true));
        start.addProperty("creationKind", new ComposedSchema().addAllOfItem(ref("NasProjectCreationKind")).nullable(true));
        start.addProperty("projectAttributes", new ComposedSchema().addAllOfItem(ref("NasProjectAttributes")).nullable(true));
        required(start);
        start.setRequired(List.of("expectedCandidateRowVersion", "expectedRootRowVersion", "mode", "createProject"));
        components.addSchemas("NasInitializationStartRequest", start);

        var resume = new ObjectSchema();
        resume.addProperty("candidateHandle", handle("nsc"));
        resume.addProperty("expectedCandidateRowVersion", count());
        resume.addProperty("expectedRowVersion", count());
        components.addSchemas("NasInitializationResumeRequest", required(resume));
        var rebind = new ObjectSchema();
        rebind.addProperty("projectHandle", handle("nsp"));
        rebind.addProperty("expectedCandidateRowVersion", count());
        rebind.addProperty("expectedRootRowVersion", count());
        components.addSchemas("NasRootRebindRequest", required(rebind));
        var version = new ObjectSchema();
        version.addProperty("expectedRowVersion", count());
        components.addSchemas("NasInitializationVersionRequest", required(version));

        operation(api, "/discoveries", false, "discoverNasProjectRoots");
        operation(api, "/candidates/{candidateHandle}:preflight", false, "preflightNasProject");
        operation(api, "/candidates/{candidateHandle}:initialize", false, "initializeNasProject");
        operation(api, "/candidates/{candidateHandle}:rebind", false, "rebindNasProjectRoot");
        operation(api, "/projects/{projectHandle}/runs/{runHandle}", true, "readNasProjectInitialization");
        operation(api, "/projects/{projectHandle}/runs", true, "listNasProjectInitializations");
        operation(api, "/projects/by-id/{projectId}/current", true, "readCurrentNasProjectInitialization");
        operation(api, "/projects:current", false, "readCurrentNasProjectInitializationBatch");
        operation(api, "/projects/{projectHandle}/runs/{runHandle}:pause", false, "pauseNasProjectInitialization");
        operation(api, "/projects/{projectHandle}/runs/{runHandle}:retry-failed", false, "retryFailedNasProjectInitialization");
        operation(api, "/projects/{projectHandle}/runs/{runHandle}:cancel", false, "cancelNasProjectInitialization");
        operation(api, "/projects/{projectHandle}/runs/{runHandle}:resume", false, "resumeNasProjectInitialization");
    }

    private static ObjectSchema required(ObjectSchema schema) {
        schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
        return schema;
    }

    private static StringSchema enumeration(Enum<?>[] values) {
        return new StringSchema()._enum(Arrays.stream(values).map(Enum::name).toList());
    }

    private static Schema<?> handle(String prefix) { return new StringSchema().pattern(prefix + "_[a-f0-9-]{36}"); }
    private static Schema<?> count() { return new IntegerSchema().format("int64").minimum(BigDecimal.ZERO); }
    private static Schema<?> ref(String name) { return new Schema<>().$ref("#/components/schemas/" + name); }

    private static void operation(OpenAPI api, String suffix, boolean get, String id) {
        if (api.getPaths() == null || api.getPaths().get(BASE + suffix) == null) return;
        var path = api.getPaths().get(BASE + suffix);
        var operation = get ? path.getGet() : path.getPost();
        if (operation != null) operation.setOperationId(id);
    }
}
