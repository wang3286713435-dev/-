package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.nas.*;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class NasInitializationContractOpenApiConfigurationTest {
    @Test
    void publishesExactRecordFieldsOpaqueBindingsNullableRecoveryAndStableOperations() throws Exception {
        var api = new OpenAPI().paths(new Paths());
        String base = "/api/data-steward/nas-initialization";
        for (String path : List.of("/discoveries", "/candidates/{candidateHandle}:preflight",
            "/candidates/{candidateHandle}:initialize", "/candidates/{candidateHandle}:rebind",
            "/projects/{projectHandle}/runs/{runHandle}:cancel", "/projects/{projectHandle}/runs/{runHandle}:resume",
            "/projects/{projectHandle}/runs/{runHandle}:pause", "/projects/{projectHandle}/runs/{runHandle}:retry-failed", "/projects:current")) {
            api.path(base + path, new PathItem().post(new Operation()));
        }
        api.path(base + "/projects/{projectHandle}/runs/{runHandle}", new PathItem().get(new Operation()));
        api.path(base + "/projects/{projectHandle}/runs", new PathItem().get(new Operation()));
        api.path(base + "/projects/by-id/{projectId}/current", new PathItem().get(new Operation()));
        api.getPaths().get(base + "/candidates/{candidateHandle}:initialize").getPost().addParametersItem(
            new io.swagger.v3.oas.models.parameters.HeaderParameter().name("Idempotency-Key").required(true)
                .schema(new io.swagger.v3.oas.models.media.StringSchema()));
        NasInitializationContractOpenApiConfiguration.customize(api);
        var schemas = api.getComponents().getSchemas();
        for (Class<?> record : List.of(NasInitializationRoot.class, NasInitializationRun.class, NasInitializationProgress.class,
            NasProjectDiscovery.class, NasProjectPreflight.class, NasInitializationStartRequest.class, NasProjectAttributes.class,
            NasInitializationResumeRequest.class, NasRootRebindRequest.class, NasInitializationVersionRequest.class,
            NasInitializationRunPage.class, NasProjectInitializationCurrent.class, NasProjectInitializationSummary.class,
            NasProjectInitializationBatch.class, NasProjectInitializationBatchRequest.class,
            NasInitializationDeferred.class, NasInitializationDeferredReason.class, NasInitializationCapacityDetail.class)) {
            assertThat(schemas.get(record.getSimpleName()).getProperties().keySet())
                .containsExactlyElementsOf(Arrays.stream(record.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName).toList());
        }
        assertThat(schemas.get("NasProjectCandidate").getProperties().keySet())
            .containsExactly("candidateHandle", "name", "identityAvailable");
        assertThat(((io.swagger.v3.oas.models.media.Schema<?>) schemas.get("NasProjectPreflight").getProperties().get("currentRun")).getNullable()).isTrue();
        assertThat(schemas.get("NasInitializationStartRequest").getRequired()).doesNotContain("projectManagerUserId", "creationKind", "projectAttributes");
        assertThat(schemas.get("NasProjectCreationKind").getEnum()).containsExactlyElementsOf(
            Arrays.stream(NasProjectCreationKind.values()).map(Enum::name).toList());
        assertThat(schemas.get("NasInitializationRun").getRequired()).doesNotContain("deferred");
        assertThat(((io.swagger.v3.oas.models.media.Schema<?>) schemas.get("NasInitializationDeferred").getProperties().get("deferredFiles")).getNullable()).isTrue();
        assertThat(api.getPaths().get(base + "/candidates/{candidateHandle}:initialize").getPost().getOperationId())
            .isEqualTo("initializeNasProject");
        assertThat(api.getPaths().get(base + "/projects/{projectHandle}/runs/{runHandle}:resume").getPost().getOperationId())
            .isEqualTo("resumeNasProjectInitialization");
        assertThat(schemas.get("NasInitializationPhase").getEnum()).containsExactlyElementsOf(Arrays.stream(NasInitializationPhase.values()).map(Enum::name).toList());
        String serialized = io.swagger.v3.core.util.Json.pretty(api);
        assertThat(serialized).doesNotContain("sourcePath", "mappingId", "identityDigest", "objectKey", "bucket", "leaseToken");
        com.fasterxml.jackson.databind.JsonNode tree = io.swagger.v3.core.util.Json.mapper().valueToTree(api);
        assertThat(tree.path("components").path("schemas").path("NasProjectPreflight").path("properties")
            .path("currentRun").path("nullable").asBoolean()).isTrue();
        String export = System.getProperty("nas.contract.output");
        if (export != null) java.nio.file.Files.writeString(java.nio.file.Path.of(export), serialized);
    }

    @Test
    void doesNotInventMissingRuntimeRoutes() {
        var api = new OpenAPI();
        NasInitializationContractOpenApiConfiguration.customize(api);
        assertThat(api.getPaths()).isNull();
    }
}
