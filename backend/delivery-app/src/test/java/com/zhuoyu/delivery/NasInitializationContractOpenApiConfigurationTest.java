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
    void publishesExactRecordFieldsOpaqueBindingsNullableRecoveryAndStableOperations() {
        var api = new OpenAPI().paths(new Paths());
        String base = "/api/data-steward/nas-initialization";
        for (String path : List.of("/discoveries", "/candidates/{candidateHandle}:preflight",
            "/candidates/{candidateHandle}:initialize", "/candidates/{candidateHandle}:rebind",
            "/projects/{projectHandle}/runs/{runHandle}:cancel", "/projects/{projectHandle}/runs/{runHandle}:resume")) {
            api.path(base + path, new PathItem().post(new Operation()));
        }
        api.path(base + "/projects/{projectHandle}/runs/{runHandle}", new PathItem().get(new Operation()));
        NasInitializationContractOpenApiConfiguration.customize(api);
        var schemas = api.getComponents().getSchemas();
        for (Class<?> record : List.of(NasInitializationRoot.class, NasInitializationRun.class, NasInitializationProgress.class,
            NasProjectDiscovery.class, NasProjectPreflight.class, NasInitializationStartRequest.class,
            NasInitializationResumeRequest.class, NasRootRebindRequest.class, NasInitializationVersionRequest.class)) {
            assertThat(schemas.get(record.getSimpleName()).getProperties().keySet())
                .containsExactlyElementsOf(Arrays.stream(record.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName).toList());
        }
        assertThat(schemas.get("NasProjectCandidate").getProperties().keySet())
            .containsExactly("candidateHandle", "name", "identityAvailable");
        assertThat(((io.swagger.v3.oas.models.media.Schema<?>) schemas.get("NasProjectPreflight").getProperties().get("currentRun")).getNullable()).isTrue();
        assertThat(schemas.get("NasInitializationStartRequest").getRequired()).doesNotContain("projectManagerUserId");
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
    }

    @Test
    void doesNotInventMissingRuntimeRoutes() {
        var api = new OpenAPI();
        NasInitializationContractOpenApiConfiguration.customize(api);
        assertThat(api.getPaths()).isNull();
    }
}
