package com.zhuoyu.delivery;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class UnifiedFileContractOpenApiConfiguration {

    private static final List<String> ID_FIELDS = List.of(
        "directoryId",
        "parentId",
        "fileId",
        "revisionId",
        "trashEntryId",
        "copyTaskId",
        "zipTaskId",
        "uploadSessionId"
    );

    @Bean
    OpenApiCustomizer unifiedFileContractOpenApiCustomizer() {
        return UnifiedFileContractOpenApiConfiguration::customize;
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

        addEnum(components, "FileAction", Arrays.stream(FileAction.values()).map(Enum::name).toList());
        addEnum(
            components,
            "UnifiedFileErrorCode",
            Arrays.stream(UnifiedFileErrorCode.values()).map(Enum::name).toList()
        );
        components.addSchemas("UnifiedFileResourceIdentity", resourceIdentitySchema());
        components.addSchemas("UnifiedFileResourceAccess", resourceAccessSchema());
    }

    private static ObjectSchema resourceIdentitySchema() {
        ObjectSchema schema = new ObjectSchema();
        ID_FIELDS.forEach(field -> schema.addProperty(field, new StringSchema().nullable(true)));
        schema.setRequired(ID_FIELDS);
        schema.setDescription("Opaque stable identities. Legacy paths and database row ids are not wire identifiers.");
        return schema;
    }

    private static ObjectSchema resourceAccessSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty(
            "identity",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceIdentity")
        );
        schema.addProperty("resourceType", new StringSchema()._enum(List.of("DIRECTORY", "FILE")));
        schema.addProperty("lifecycleState", new StringSchema());
        schema.addProperty("storageState", new StringSchema());
        schema.addProperty(
            "allowedActions",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/FileAction"))
        );
        schema.setRequired(List.of(
            "projectId",
            "identity",
            "resourceType",
            "lifecycleState",
            "storageState",
            "allowedActions"
        ));
        return schema;
    }

    private static void addEnum(Components components, String name, List<String> values) {
        components.addSchemas(name, new StringSchema()._enum(values));
    }
}
