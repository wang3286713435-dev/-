package com.zhuoyu.delivery;

import com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.DateTimeSchema;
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

        var root = new ObjectSchema();
        root.addProperty("projectHandle", handle("nsp"));
        for (String name : List.of("rowVersion", "latestGeneration", "publishedGeneration")) root.addProperty(name, count());
        root.addProperty("ruleVersion", new StringSchema());
        components.addSchemas("NasInitializationRoot", required(root));

        var progress = new ObjectSchema();
        for (String name : List.of("observed", "eligible", "objectified", "verified", "excluded", "waiting", "problem", "observedBytes", "verifiedBytes")) {
            progress.addProperty(name, count());
        }
        components.addSchemas("NasInitializationProgress", required(progress));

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
        components.addSchemas("NasInitializationRun", required(run));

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
