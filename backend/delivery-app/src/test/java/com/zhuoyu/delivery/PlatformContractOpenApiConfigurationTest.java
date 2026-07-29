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

    @Test
    void publishes_collaboration_messaging_contracts_and_nullable_references() {
        Components components = new Components()
            .addSchemas("MemberSummary", new ObjectSchema()
                .addProperty("memberId", new StringSchema())
                .addProperty("displayName", new StringSchema()))
            .addSchemas("Message", new ObjectSchema()
                .addProperty("messageId", new StringSchema())
                .addProperty("type", new StringSchema())
                .addProperty("sequence", new StringSchema()))
            .addSchemas("ConversationSummary", new ObjectSchema()
                .addProperty("conversationId", new StringSchema())
                .addProperty("type", new StringSchema())
                .addProperty("counterpart", new Schema<>().$ref("#/components/schemas/MemberSummary"))
                .addProperty("lastMessage", new Schema<>().$ref("#/components/schemas/Message")))
            .addSchemas("ConversationListResponse", new ObjectSchema()
                .addProperty("projectId", new IntegerSchema())
                .addProperty("nextCursor", new StringSchema())
                .addProperty("incrementalCursor", new StringSchema()))
            .addSchemas("MessagePage", new ObjectSchema()
                .addProperty("projectId", new IntegerSchema())
                .addProperty("olderCursor", new StringSchema())
                .addProperty("incrementalCursor", new StringSchema()))
            .addSchemas("MentionPage", new ObjectSchema()
                .addProperty("projectId", new IntegerSchema())
                .addProperty("olderCursor", new StringSchema())
                .addProperty("incrementalCursor", new StringSchema()))
            .addSchemas("AuditTarget", new ObjectSchema()
                .addProperty("type", new StringSchema())
                .addProperty("id", new StringSchema()))
            .addSchemas("AuditEvent", new ObjectSchema()
                .addProperty("traceId", new StringSchema())
                .addProperty("actor", new StringSchema())
                .addProperty("target", new Schema<>().$ref("#/components/schemas/AuditTarget")))
            .addSchemas("AuditEventPage", new ObjectSchema()
                .addProperty("projectId", new IntegerSchema())
                .addProperty("items", new ArraySchema()
                    .items(new Schema<>().$ref("#/components/schemas/AuditEvent")))
                .addProperty("nextCursor", new StringSchema())
                .addProperty("hasMore", new io.swagger.v3.oas.models.media.BooleanSchema()));
        OpenAPI openApi = new OpenAPI().components(components);

        PlatformContractOpenApiConfiguration.customize(openApi);

        assertThat(components.getSchemas().get("Message").getRequired())
            .containsExactlyInAnyOrder("messageId", "type", "sequence");
        assertThat(components.getSchemas().get("ConversationSummary").getRequired())
            .containsExactlyInAnyOrder("conversationId", "type", "counterpart", "lastMessage");
        assertThat(components.getSchemas().get("CollaborationMessageType").getEnum())
            .containsExactly("TEXT");
        assertThat(components.getSchemas().get("CollaborationConversationType").getEnum())
            .containsExactly("PROJECT_DISCUSSION", "DIRECT");
        assertThat(((Schema<?>) components.getSchemas().get("Message").getProperties().get("type")).get$ref())
            .isEqualTo("#/components/schemas/CollaborationMessageType");
        assertThat(((Schema<?>) components.getSchemas().get("ConversationSummary").getProperties().get("type")).get$ref())
            .isEqualTo("#/components/schemas/CollaborationConversationType");
        assertThat(((Schema<?>) components.getSchemas().get("ConversationSummary").getProperties().get("counterpart")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("ConversationSummary").getProperties().get("lastMessage")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("ConversationListResponse").getProperties().get("incrementalCursor")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("ConversationListResponse").getProperties().get("nextCursor")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("MessagePage").getProperties().get("olderCursor")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("MessagePage").getProperties().get("incrementalCursor")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("MentionPage").getProperties().get("olderCursor")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("MentionPage").getProperties().get("incrementalCursor")).getNullable())
            .isTrue();
        assertThat(components.getSchemas().get("AuditEvent").getRequired())
            .containsExactlyInAnyOrder("traceId", "actor", "target");
        assertThat(((Schema<?>) components.getSchemas().get("AuditEvent").getProperties().get("traceId")).getNullable())
            .isTrue();
        assertThat(components.getSchemas().get("AuditEventPage").getRequired())
            .containsExactlyInAnyOrder("projectId", "items", "nextCursor", "hasMore");
        assertThat(((Schema<?>) components.getSchemas().get("AuditEventPage").getProperties().get("nextCursor")).getNullable())
            .isTrue();
    }
}
