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

    @Test
    void publishes_collaboration_project_member_directory_contract() {
        Components components = new Components()
            .addSchemas("CollaborationProjectMemberDirectoryEntry", new ObjectSchema()
                .addProperty("memberId", new IntegerSchema())
                .addProperty("userId", new IntegerSchema())
                .addProperty("displayName", new StringSchema())
                .addProperty("phoneMasked", new StringSchema())
                .addProperty("memberType", new StringSchema())
                .addProperty("unitId", new IntegerSchema())
                .addProperty("unitName", new StringSchema())
                .addProperty("roleIds", new ArraySchema().items(new IntegerSchema()))
                .addProperty("roleNames", new ArraySchema().items(new StringSchema()))
                .addProperty("status", new StringSchema())
                .addProperty("authVersion", new IntegerSchema())
                .addProperty("directConversationState", new StringSchema())
                .addProperty("directConversationTargetId", new StringSchema())
                .addProperty("isCurrentUser", new io.swagger.v3.oas.models.media.BooleanSchema()));
        OpenAPI openApi = new OpenAPI().components(components);

        PlatformContractOpenApiConfiguration.customize(openApi);

        assertThat(components.getSchemas().get("DirectConversationState").getEnum())
            .containsExactly(
                "AVAILABLE",
                "SELF",
                "REQUESTER_CHAT_FORBIDDEN",
                "TARGET_CHAT_UNAVAILABLE",
                "EXTERNAL",
                "MEMBER_DISABLED"
            );
        Schema<?> directory = components.getSchemas()
            .get("CollaborationProjectMemberDirectoryEntry");
        assertThat(directory.getRequired()).containsExactlyInAnyOrder(
            "memberId",
            "userId",
            "displayName",
            "phoneMasked",
            "memberType",
            "unitId",
            "unitName",
            "roleIds",
            "roleNames",
            "status",
            "authVersion",
            "directConversationState",
            "directConversationTargetId",
            "isCurrentUser"
        );
        assertThat(((Schema<?>) directory.getProperties().get("phoneMasked")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) directory.getProperties().get("unitId")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) directory.getProperties().get("unitName")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) directory.getProperties().get("directConversationTargetId")).getNullable())
            .isTrue();
        assertThat(((Schema<?>) directory.getProperties().get("directConversationState")).get$ref())
            .isEqualTo("#/components/schemas/DirectConversationState");
    }

    @Test
    void publishes_mobile_messaging_error_contract() {
        OpenAPI openApi = new OpenAPI().components(new Components());

        PlatformContractOpenApiConfiguration.customize(openApi);

        assertThat(openApi.getComponents().getSchemas().get("MobileMessagingErrorCode").getEnum())
            .containsExactly(
                "MOBILE_MESSAGING_SESSION_EXPIRED",
                "MOBILE_MESSAGING_ACCOUNT_DISABLED",
                "MOBILE_MESSAGING_PROJECT_ACCESS_REVOKED",
                "MOBILE_MESSAGING_PROJECT_INACTIVE",
                "MOBILE_MESSAGING_VIEW_FORBIDDEN",
                "MOBILE_MESSAGING_SEND_FORBIDDEN",
                "MOBILE_MESSAGING_CONVERSATION_UNAVAILABLE",
                "MOBILE_MESSAGING_MEMBER_UNAVAILABLE",
                "MOBILE_MESSAGING_RATE_LIMITED",
                "MOBILE_MESSAGING_IDEMPOTENCY_CONFLICT",
                "MOBILE_MESSAGING_CURSOR_INVALID",
                "MOBILE_MESSAGING_NOTIFICATION_UNAVAILABLE"
            );
    }

    @Test
    void publishes_named_bim_lw_viewer_contracts_and_nullability() {
        Components components = new Components()
            .addSchemas("ReadyModelSummary", new ObjectSchema()
                .addProperty("modelId", new StringSchema())
                .addProperty("revisionId", new StringSchema()))
            .addSchemas("ReadyModelPage", new ObjectSchema()
                .addProperty("projectId", new StringSchema())
                .addProperty("items", new ArraySchema()
                    .items(new Schema<>().$ref("#/components/schemas/ReadyModelSummary")))
                .addProperty("nextCursor", new StringSchema())
                .addProperty("hasMore", new io.swagger.v3.oas.models.media.BooleanSchema()))
            .addSchemas("ViewerLaunch", new ObjectSchema()
                .addProperty("launchCode", new StringSchema())
                .addProperty("allowedActions", new ArraySchema().items(new StringSchema())))
            .addSchemas("ViewerLaunchExchangeRequest", new ObjectSchema()
                .addProperty("launchCode", new StringSchema()))
            .addSchemas("ViewerSession", new ObjectSchema()
                .addProperty("sessionHandle", new StringSchema())
                .addProperty("allowedActions", new ArraySchema().items(new StringSchema())))
            .addSchemas("ViewerArtifact", new ObjectSchema()
                .addProperty("artifactHandle", new StringSchema())
                .addProperty("artifactCode", new StringSchema()))
            .addSchemas("ViewerArtifactCatalog", new ObjectSchema()
                .addProperty("artifacts", new ArraySchema()
                    .items(new Schema<>().$ref("#/components/schemas/ViewerArtifact"))))
            .addSchemas("ComponentRow", new ObjectSchema()
                .addProperty("componentUuid", new StringSchema())
                .addProperty("platformComponentLocator", new StringSchema())
                .addProperty("componentLocalId", new StringSchema())
                .addProperty("componentCategory", new StringSchema())
                .addProperty("componentType", new StringSchema())
                .addProperty("floorName", new StringSchema())
                .addProperty("componentLocalCode", new StringSchema())
                .addProperty("sourceNativeId", new StringSchema())
                .addProperty("standardMappingStatus", new StringSchema()))
            .addSchemas("ComponentPage", new ObjectSchema()
                .addProperty("projectId", new StringSchema())
                .addProperty("filePlatformCode", new StringSchema())
                .addProperty("items", new ArraySchema()
                    .items(new Schema<>().$ref("#/components/schemas/ComponentRow")))
                .addProperty("nextCursor", new StringSchema()));
        OpenAPI openApi = new OpenAPI().components(components);

        PlatformContractOpenApiConfiguration.customize(openApi);

        assertThat(components.getSchemas().get("ViewerAction").getEnum()).containsExactly(
            "VIEW_MODEL", "VIEW_COMPONENT_LIST", "VIEW_COMPONENT_PROPERTIES", "VIEW_MODEL_DRAWINGS"
        );
        assertThat(components.getSchemas().get("ViewerArtifactCode").getEnum()).containsExactly(
            "FRAGMENTS_MODEL", "PROPERTIES", "RELATIONS", "COMPONENT_INDEX", "MODEL_METADATA",
            "QUALITY_REPORT", "THUMBNAIL_IMAGE", "PREVIEW_IMAGE", "MANIFEST"
        );
        assertThat(components.getSchemas().get("StandardMappingStatus").getEnum()).containsExactly(
            "UNMAPPED", "MAPPED", "AMBIGUOUS"
        );
        assertThat(((ArraySchema) components.getSchemas().get("ViewerLaunch")
            .getProperties().get("allowedActions")).getItems().get$ref())
            .isEqualTo("#/components/schemas/ViewerAction");
        assertThat(((ArraySchema) components.getSchemas().get("ViewerSession")
            .getProperties().get("allowedActions")).getItems().get$ref())
            .isEqualTo("#/components/schemas/ViewerAction");
        assertThat(((Schema<?>) components.getSchemas().get("ViewerArtifact")
            .getProperties().get("artifactCode")).get$ref())
            .isEqualTo("#/components/schemas/ViewerArtifactCode");
        assertThat(((Schema<?>) components.getSchemas().get("ComponentRow")
            .getProperties().get("standardMappingStatus")).get$ref())
            .isEqualTo("#/components/schemas/StandardMappingStatus");
        assertThat(components.getSchemas().get("ViewerLaunch").getRequired())
            .containsExactlyInAnyOrder("launchCode", "allowedActions");
        assertThat(((Schema<?>) components.getSchemas().get("ReadyModelPage")
            .getProperties().get("nextCursor")).getNullable()).isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("ComponentPage")
            .getProperties().get("filePlatformCode")).getNullable()).isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("ComponentPage")
            .getProperties().get("nextCursor")).getNullable()).isTrue();
        for (String field : List.of(
            "componentUuid", "platformComponentLocator", "componentCategory", "componentType",
            "floorName", "componentLocalCode", "sourceNativeId"
        )) {
            assertThat(((Schema<?>) components.getSchemas().get("ComponentRow")
                .getProperties().get(field)).getNullable()).as(field).isTrue();
        }
    }

    @Test
    void publishes_required_project_bim_lw_dashboard_fields_without_forcing_optional_progress() {
        Components components = new Components()
            .addSchemas("ProjectBimLwSummary", new ObjectSchema()
                .addProperty("ifcTotal", new IntegerSchema())
                .addProperty("rvtTotal", new IntegerSchema())
                .addProperty("ready", new IntegerSchema())
                .addProperty("queued", new IntegerSchema())
                .addProperty("running", new IntegerSchema())
                .addProperty("failed", new IntegerSchema())
                .addProperty("notLightweighted", new IntegerSchema())
                .addProperty("sourceNotReady", new IntegerSchema()))
            .addSchemas("ProjectBimLwItem", new ObjectSchema()
                .addProperty("fileId", new StringSchema())
                .addProperty("fileName", new StringSchema())
                .addProperty("sourceFormat", new StringSchema())
                .addProperty("sourceRevisionId", new StringSchema())
                .addProperty("sourceChecksum", new StringSchema())
                .addProperty("sourceSizeBytes", new IntegerSchema())
                .addProperty("state", new StringSchema())
                .addProperty("phase", new StringSchema())
                .addProperty("progressBasisPoints", new IntegerSchema())
                .addProperty("allowedActions", new ArraySchema().items(new StringSchema())))
            .addSchemas("ProjectBimLwExecutionCapability", new ObjectSchema()
                .addProperty("route", new StringSchema())
                .addProperty("availability", new StringSchema())
                .addProperty("maxConcurrent", new IntegerSchema()))
            .addSchemas("ProjectBimLwDashboard", new ObjectSchema()
                .addProperty("projectId", new StringSchema())
                .addProperty("summary", new Schema<>().$ref("#/components/schemas/ProjectBimLwSummary"))
                .addProperty("items", new ArraySchema()
                    .items(new Schema<>().$ref("#/components/schemas/ProjectBimLwItem")))
                .addProperty("nextCursor", new StringSchema())
                .addProperty("hasMore", new io.swagger.v3.oas.models.media.BooleanSchema())
                .addProperty("executionCapability", new Schema<>().$ref("#/components/schemas/ProjectBimLwExecutionCapability")));

        PlatformContractOpenApiConfiguration.customize(
            new OpenAPI().components(components)
        );

        assertThat(components.getSchemas().get("ProjectBimLwSummary").getRequired())
            .containsExactlyInAnyOrder(
                "ifcTotal", "rvtTotal", "ready", "queued", "running",
                "failed", "notLightweighted", "sourceNotReady"
            );
        assertThat(components.getSchemas().get("ProjectBimLwItem").getRequired())
            .containsExactlyInAnyOrder(
                "fileId", "fileName", "sourceFormat", "sourceSizeBytes",
                "state", "allowedActions"
            );
        assertThat(components.getSchemas().get("ProjectBimLwDashboard").getRequired())
            .containsExactlyInAnyOrder("projectId", "summary", "items", "hasMore");
        assertThat(components.getSchemas().get("ProjectBimLwItem").getRequired())
            .doesNotContain("sourceRevisionId", "sourceChecksum", "phase", "progressBasisPoints");
        assertThat(components.getSchemas().get("ProjectBimLwDashboard").getRequired())
            .doesNotContain("nextCursor", "executionCapability");
        assertThat(((Schema<?>) components.getSchemas().get("ProjectBimLwDashboard").getProperties().get("executionCapability")).getNullable())
            .isTrue();
        assertThat(components.getSchemas().get("ProjectBimLwExecutionCapability").getRequired())
            .containsExactlyInAnyOrder("route", "availability", "maxConcurrent");
        assertThat(((Schema<?>) components.getSchemas().get("ProjectBimLwExecutionCapability").getProperties().get("maxConcurrent")).getNullable())
            .isTrue();
    }

    @Test
    void publishes_cross_project_mobile_messaging_contract_nullability() {
        Components components = new Components()
            .addSchemas("MobileMessagingInboxResponse", new ObjectSchema()
                .addProperty("items", new ArraySchema().items(new ObjectSchema()))
                .addProperty("nextCursor", new StringSchema())
                .addProperty("incrementalCursor", new StringSchema())
                .addProperty("hasMore", new io.swagger.v3.oas.models.media.BooleanSchema()))
            .addSchemas("MobileMessagingMentionPage", new ObjectSchema()
                .addProperty("items", new ArraySchema().items(new ObjectSchema()))
                .addProperty("olderCursor", new StringSchema())
                .addProperty("incrementalCursor", new StringSchema()))
            .addSchemas("MobileMessagingNotificationStatus", new ObjectSchema()
                .addProperty("enabled", new io.swagger.v3.oas.models.media.BooleanSchema())
                .addProperty("deliveryState", new StringSchema())
                .addProperty("reasonCode", new StringSchema()));
        OpenAPI openApi = new OpenAPI().components(components);

        PlatformContractOpenApiConfiguration.customize(openApi);

        assertThat(components.getSchemas().get("MobileMessagingInboxResponse").getRequired())
            .containsExactlyInAnyOrder("items", "nextCursor", "incrementalCursor", "hasMore");
        assertThat(((Schema<?>) components.getSchemas().get("MobileMessagingInboxResponse")
            .getProperties().get("nextCursor")).getNullable()).isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("MobileMessagingMentionPage")
            .getProperties().get("olderCursor")).getNullable()).isTrue();
        assertThat(((Schema<?>) components.getSchemas().get("MobileMessagingNotificationStatus")
            .getProperties().get("reasonCode")).getNullable()).isTrue();
        assertThat(components.getSchemas().get("MobileNotificationDeliveryState").getEnum())
            .containsExactly("DISABLED", "NOT_BOUND", "READY", "UNAVAILABLE");
    }
}
