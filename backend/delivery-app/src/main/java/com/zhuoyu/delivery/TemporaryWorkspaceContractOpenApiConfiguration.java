package com.zhuoyu.delivery;

import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TemporaryWorkspaceContractOpenApiConfiguration {
    @Bean
    OpenApiCustomizer temporaryWorkspaceContracts() {
        return api -> {
            if (api.getComponents() == null || api.getComponents().getSchemas() == null) return;
            var schemas = api.getComponents().getSchemas();
            var item = schemas.get("ModelFileInventoryItem");
            if (item != null) {
                item.addProperty("file", new Schema<>().$ref("#/components/schemas/UnifiedFileBrowserEntry"));
                item.addProperty("conversion", new ComposedSchema().addAllOfItem(
                    new Schema<>().$ref("#/components/schemas/ProjectBimLwItem")).nullable(true));
            }
            var page = schemas.get("ModelFileInventoryPage");
            if (page != null) page.addProperty("nextCursor", new StringSchema().nullable(true));
            require(schemas.get("TemporaryWorkspace"), "projectId", "projectType", "name", "readiness");
            require(schemas.get("TemporaryWorkspaceCreateResult"), "workspace", "reused");
            require(schemas.get("TemporaryWorkspaceCapabilities"), "identity", "canCreateTemporaryWorkspace", "modelUploadFormats");
            require(schemas.get("TemporaryWorkspaceEmployee"), "userId", "displayName");
            require(schemas.get("ModelFileInventoryPage"), "projectId", "summary", "items", "hasMore");
            require(schemas.get("ModelFileInventorySummary"), "total", "ifc", "rvt", "other", "notLightweighted", "formats", "states");
            require(item, "file", "sourceFormat", "conversionSupported", "state");
            var path = api.getPaths() == null ? null : api.getPaths().get("/api/collaboration/temporary-workspaces");
            var create = path == null ? null : path.getPost();
            if (create != null && create.getParameters() != null) {
                create.getParameters().stream().filter(p -> "Idempotency-Key".equals(p.getName()))
                    .forEach(p -> p.setRequired(true));
            }
        };
    }

    private static void require(Schema<?> schema, String... fields) {
        if (schema != null) schema.setRequired(List.of(fields));
    }
}
