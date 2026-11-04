package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupApplicationService;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupDtos;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NasCopyCleanupContractOpenApiConfigurationTest {
    @Test void freezesOnlyActualRoutesSafeRecordSchemasAndIdempotencyBindings() throws Exception {
        var api = new OpenAPI().paths(new Paths());
        String base = "/api/data-steward/storage-copy-cleanup";
        for (String suffix : new String[] {"/plans", "/plans/{planHandle}:execute", "/plans/{planHandle}:pause", "/plans/{planHandle}:retry"})
            api.path(base + suffix, new PathItem().post(new Operation()));
        api.path(base + "/plans/{planHandle}", new PathItem().get(new Operation()));
        NasCopyCleanupContractOpenApiConfiguration.customize(api);
        var schemas = api.getComponents().getSchemas();
        var records = Map.of("NasCopyCleanupPlanRequest", NasCopyCleanupDtos.PlanRequest.class,
            "NasCopyCleanupCommandRequest", NasCopyCleanupDtos.CommandRequest.class,
            "NasCopyCleanupPauseRequest", NasCopyCleanupDtos.PauseRequest.class,
            "NasCopyCleanupPlanItem", NasCopyCleanupDtos.PlanItem.class,
            "NasCopyCleanupPlanSummary", NasCopyCleanupApplicationService.PlanSummary.class,
            "NasCopyCleanupPlanResult", NasCopyCleanupApplicationService.PlanResult.class,
            "NasCopyCleanupCommandReceipt", NasCopyCleanupApplicationService.CommandReceipt.class,
            "NasCopyCleanupCommandResult", NasCopyCleanupApplicationService.CommandResult.class);
        for (var record : records.entrySet()) assertThat(schemas.get(record.getKey()).getProperties().keySet())
            .containsExactlyElementsOf(Arrays.stream(record.getValue().getRecordComponents()).map(c -> c.getName()).toList());
        assertThat(api.getPaths().get(base + "/plans").getPost().getOperationId()).isEqualTo("prepareNasCopyCleanupPlan");
        assertThat(api.getPaths().get(base + "/plans/{planHandle}").getGet().getOperationId()).isEqualTo("getNasCopyCleanupPlan");
        for (var path : api.getPaths().values()) if (path.getPost() != null) {
            assertThat(path.getPost().getParameters()).anySatisfy(p -> {
                assertThat(p.getName()).isEqualTo("Idempotency-Key");
                assertThat(p.getIn()).isEqualTo("header");
                assertThat(p.getRequired()).isTrue();
            });
        }
        String serialized = io.swagger.v3.core.util.Json.pretty(api);
        assertThat(serialized).doesNotContain("objectKey", "bucket", "physicalVersion", "sourcePath", "leaseToken", "commandId");
        var missing = new OpenAPI();
        NasCopyCleanupContractOpenApiConfiguration.customize(missing);
        assertThat(missing.getPaths()).isNull();
        String output = System.getProperty("nas.cleanup.contract.output");
        if (output != null) java.nio.file.Files.writeString(java.nio.file.Path.of(output), serialized);
    }
}
