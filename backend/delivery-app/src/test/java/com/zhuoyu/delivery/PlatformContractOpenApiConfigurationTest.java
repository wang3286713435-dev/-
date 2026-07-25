package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlatformContractOpenApiConfigurationTest {

    @Test
    void publishes_named_mobile_contracts_and_response_nullability() {
        Components components = new Components()
            .addSchemas("ProjectFileDto", new ObjectSchema()
                .addProperty("fileId", new IntegerSchema())
                .addProperty("fileName", new StringSchema()))
            .addSchemas("MobileSessionDto", new ObjectSchema()
                .addProperty("accessToken", new StringSchema())
                .addProperty("currentProjectId", new IntegerSchema()))
            .addSchemas("MobileViewerLaunchDto", new ObjectSchema()
                .addProperty("launchId", new StringSchema())
                .addProperty("entryPath", new StringSchema()))
            .addSchemas("EmployeeProfileDto", new ObjectSchema()
                .addProperty("userId", new IntegerSchema())
                .addProperty("systemRoleCodes", new ArraySchema().items(new StringSchema())));
        OpenAPI openApi = new OpenAPI().components(components);

        PlatformContractOpenApiConfiguration.customize(openApi);

        assertThat(components.getSchemas().get("AuthState").getEnum()).containsExactly(
            "AUTHENTICATED",
            "PHONE_BINDING_REQUIRED",
            "REGISTRATION_REQUIRED",
            "APPROVAL_PENDING",
            "REJECTED",
            "ACCOUNT_DISABLED"
        );
        assertThat(components.getSchemas().get("UploadState").getEnum()).containsExactly(
            "UPLOADING", "SCANNING", "AVAILABLE", "REJECTED"
        );
        assertThat(components.getSchemas().get("ApiResponse").getProperties().keySet()).containsExactlyInAnyOrder(
            "code", "message", "data", "traceId", "timestamp"
        );
        assertThat(components.getSchemas().get("CursorPage").getProperties().keySet()).containsExactlyInAnyOrder(
            "items", "nextCursor", "hasMore"
        );
        assertThat(components.getSchemas().get("ProjectFileDto").getRequired())
            .containsExactlyInAnyOrder("fileId", "fileName");
        assertThat(components.getSchemas().get("MobileSessionDto").getRequired())
            .containsExactlyInAnyOrder("accessToken", "currentProjectId");
        assertThat(((Schema<?>) components.getSchemas().get("MobileSessionDto").getProperties().get("currentProjectId")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("MobileViewerLaunchDto").getProperties().get("entryPath")).getEnum())
            .isEqualTo(List.of("/mobile-viewer"));
        assertThat(components.getSchemas().get("EmployeeProfileDto").getRequired())
            .contains("systemRoleCodes");
    }
}
