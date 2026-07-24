package com.zhuoyu.delivery;

import com.zhuoyu.delivery.mobile.file.MobileUnifiedFileRoutes;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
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
        addEnum(
            components,
            "FileSearchScope",
            Arrays.stream(FileSearchScope.values()).map(Enum::name).toList()
        );
        addEnum(
            components,
            "FileDirectoryIdentityMode",
            Arrays.stream(FileDirectoryIdentityMode.values()).map(Enum::name).toList()
        );
        components.addSchemas("UnifiedFileResourceIdentity", resourceIdentitySchema());
        components.addSchemas("UnifiedFileResourceAccess", resourceAccessSchema());
        components.addSchemas("UnifiedFileBreadcrumb", breadcrumbSchema());
        components.addSchemas("UnifiedFileBrowserEntry", browserEntrySchema());
        components.addSchemas("UnifiedFileBrowserPage", browserPageSchema());
        components.addSchemas("UnifiedFileDetail", fileDetailSchema());
        components.addSchemas("UnifiedFileAccessTicket", fileAccessTicketSchema());
        freezeMobileFileAccessOperationIds(openApi);
    }

    private static void freezeMobileFileAccessOperationIds(OpenAPI openApi) {
        if (openApi.getPaths() == null) {
            return;
        }
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.CURRENT_PREVIEW_TICKET,
            true,
            "createMobileCurrentFilePreviewTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.CURRENT_DOWNLOAD_TICKET,
            true,
            "createMobileCurrentFileDownloadTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.REVISION_PREVIEW_TICKET,
            true,
            "createMobileRevisionFilePreviewTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.REVISION_DOWNLOAD_TICKET,
            true,
            "createMobileRevisionFileDownloadTicket"
        );
        setOperationId(
            openApi,
            MobileUnifiedFileRoutes.CONTENT,
            false,
            "readMobileFileAccessTicketContent"
        );
    }

    private static void setOperationId(
        OpenAPI openApi,
        String path,
        boolean post,
        String operationId
    ) {
        PathItem item = openApi.getPaths().get(path);
        if (item == null) {
            return;
        }
        Operation operation = post ? item.getPost() : item.getGet();
        if (operation != null) {
            operation.setOperationId(operationId);
        }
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

    private static ObjectSchema breadcrumbSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("directoryId", new StringSchema());
        schema.addProperty("name", new StringSchema());
        schema.setRequired(List.of("directoryId", "name"));
        return schema;
    }

    private static ObjectSchema browserEntrySchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty(
            "access",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceAccess")
        );
        schema.addProperty("name", new StringSchema());
        schema.addProperty("extension", new StringSchema().nullable(true));
        schema.addProperty("mimeType", new StringSchema().nullable(true));
        schema.addProperty("sizeBytes", new IntegerSchema().format("int64").nullable(true));
        schema.addProperty("revisionNumber", new IntegerSchema().format("int32").nullable(true));
        schema.addProperty("modifiedAt", new StringSchema().format("date-time").nullable(true));
        schema.addProperty("hasChildren", new BooleanSchema());
        schema.addProperty("locationLabel", new StringSchema().nullable(true));
        schema.setRequired(List.of(
            "access",
            "name",
            "extension",
            "mimeType",
            "sizeBytes",
            "revisionNumber",
            "modifiedAt",
            "hasChildren",
            "locationLabel"
        ));
        return schema;
    }

    private static ObjectSchema browserPageSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty("directoryId", new StringSchema());
        schema.addProperty(
            "identityMode",
            new Schema<>().$ref("#/components/schemas/FileDirectoryIdentityMode")
        );
        schema.addProperty(
            "breadcrumbs",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/UnifiedFileBreadcrumb"))
        );
        schema.addProperty(
            "items",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/UnifiedFileBrowserEntry"))
        );
        schema.addProperty("nextCursor", new StringSchema().nullable(true));
        schema.addProperty("hasMore", new BooleanSchema());
        schema.addProperty("total", new IntegerSchema().format("int64"));
        schema.setRequired(List.of(
            "projectId",
            "directoryId",
            "identityMode",
            "breadcrumbs",
            "items",
            "nextCursor",
            "hasMore",
            "total"
        ));
        return schema;
    }

    private static ObjectSchema fileDetailSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty(
            "access",
            new Schema<>().$ref("#/components/schemas/UnifiedFileResourceAccess")
        );
        schema.addProperty("name", new StringSchema());
        schema.addProperty("extension", new StringSchema().nullable(true));
        schema.addProperty("mimeType", new StringSchema().nullable(true));
        schema.addProperty("fileKind", new StringSchema().nullable(true));
        schema.addProperty("sizeBytes", new IntegerSchema().format("int64").nullable(true));
        schema.addProperty("revisionNumber", new IntegerSchema().format("int32").nullable(true));
        schema.addProperty("versionLabel", new StringSchema().nullable(true));
        schema.addProperty("disciplineCode", new StringSchema().nullable(true));
        schema.addProperty("businessCategory", new StringSchema().nullable(true));
        schema.addProperty("createdAt", new StringSchema().format("date-time").nullable(true));
        schema.addProperty("modifiedAt", new StringSchema().format("date-time").nullable(true));
        schema.addProperty("createdByName", new StringSchema().nullable(true));
        schema.addProperty("modifiedByName", new StringSchema().nullable(true));
        schema.addProperty("locationLabel", new StringSchema().nullable(true));
        schema.addProperty("previewState", new StringSchema());
        schema.addProperty("modelState", new StringSchema().nullable(true));
        schema.setRequired(List.of(
            "access",
            "name",
            "extension",
            "mimeType",
            "fileKind",
            "sizeBytes",
            "revisionNumber",
            "versionLabel",
            "disciplineCode",
            "businessCategory",
            "createdAt",
            "modifiedAt",
            "createdByName",
            "modifiedByName",
            "locationLabel",
            "previewState",
            "modelState"
        ));
        return schema;
    }

    private static ObjectSchema fileAccessTicketSchema() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("projectId", new StringSchema());
        schema.addProperty("fileId", new StringSchema());
        schema.addProperty("revisionId", new StringSchema().nullable(true));
        schema.addProperty("action", new Schema<>().$ref("#/components/schemas/FileAction"));
        schema.addProperty("contentPath", new StringSchema());
        schema.addProperty("expiresAt", new StringSchema().format("date-time"));
        schema.addProperty("rangeSupported", new BooleanSchema());
        schema.setRequired(List.of(
            "projectId",
            "fileId",
            "revisionId",
            "action",
            "contentPath",
            "expiresAt",
            "rangeSupported"
        ));
        schema.setDescription(
            "Short-lived opaque file access ticket. Storage location and credentials are never exposed."
        );
        return schema;
    }

    private static void addEnum(Components components, String name, List<String> values) {
        components.addSchemas(name, new StringSchema()._enum(values));
    }
}
