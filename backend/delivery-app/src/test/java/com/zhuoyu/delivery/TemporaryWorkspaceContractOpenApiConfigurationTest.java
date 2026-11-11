package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.Test;

class TemporaryWorkspaceContractOpenApiConfigurationTest {
    @Test
    void declaresAbsentConversionAndTerminalCursorAsNullable() {
        var item = new Schema<>();
        var page = new Schema<>();
        var api = new OpenAPI().components(new Components()
            .addSchemas("ModelFileInventoryItem", item)
            .addSchemas("ModelFileInventoryPage", page));

        new TemporaryWorkspaceContractOpenApiConfiguration().temporaryWorkspaceContracts().customise(api);

        Schema<?> conversion = (Schema<?>) item.getProperties().get("conversion");
        assertThat(conversion).isNotNull();
        assertThat(conversion.getNullable()).isTrue();
        assertThat(((Schema<?>) conversion.getAllOf().getFirst()).get$ref())
            .isEqualTo("#/components/schemas/ProjectBimLwItem");
        assertThat(page.getProperties().get("nextCursor").getNullable()).isTrue();
    }
}
