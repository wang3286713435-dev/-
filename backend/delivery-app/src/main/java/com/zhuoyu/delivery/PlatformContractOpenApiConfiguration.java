package com.zhuoyu.delivery;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.DateTimeSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Publishes the mobile contract as a stable OpenAPI source for all three clients.
 *
 * <p>Springdoc normally inlines Java enums and does not mark record response
 * components as required. Java records are serialized with every component,
 * including nullable values, so this customizer makes those runtime semantics
 * explicit before the TypeScript contract generator reads the document.</p>
 */
@Configuration
public class PlatformContractOpenApiConfiguration {

    private static final Set<String> RECORD_RESPONSES = Set.of(
        "MobileSessionDto",
        "RegistrationDto",
        "WechatExchangeResponse",
        "ProjectSummaryResponse",
        "MenuItemResponse",
        "CurrentUserResponse",
        "EmployeeProfileDto",
        "DeviceSessionDto",
        "DeviceSessionListResponse",
        "EmployeeRegistrationSummaryDto",
        "EmployeeRegistrationDecisionDto",
        "RegistrationOptionDto",
        "RegistrationProjectOptionDto",
        "EmployeeRegistrationApprovalOptionsDto",
        "MobileProjectDto",
        "ProjectEntryDto",
        "ProjectDirectoryDto",
        "ProjectFileDto",
        "ProjectFilePageDto",
        "UploadDto",
        "FileAccessTicketDto",
        "ProjectChangeDto",
        "ProjectChangesDto",
        "LightweightJobDto",
        "MobileBimModelDto",
        "MobileBimModelListDto",
        "MobileViewerLaunchDto",
        "MobileViewerSessionDto",
        "PendingDownloadDto",
        "PendingDownloadListResponse",
        "CollaborationProjectMemberDirectoryEntry",
        "MemberSummary",
        "Message",
        "ConversationSummary",
        "ConversationListResponse",
        "DirectConversationRequest",
        "DirectConversationResponse",
        "SendMessageRequest",
        "SendMessageResponse",
        "MessagePage",
        "ReadPositionRequest",
        "ReadPositionResponse",
        "UnreadSummaryResponse",
        "MentionPage",
        "MentionCandidateListResponse",
        "MobileMessagingProjectSummary",
        "MobileMessagingInboxItem",
        "MobileMessagingInboxResponse",
        "MobileMessagingProjectUnreadSummary",
        "MobileMessagingUnreadSummaryResponse",
        "MobileMessagingMentionItem",
        "MobileMessagingMentionPage",
        "MobileMessagingNotificationPreferenceRequest",
        "MobileMessagingNotificationStatus",
        "AuditTarget",
        "AuditEvent",
        "AuditEventPage",
        "ReadyModelSummary",
        "ReadyModelPage",
        "ViewerLaunch",
        "ViewerLaunchExchangeRequest",
        "ViewerSession",
        "ViewerArtifact",
        "ViewerArtifactCatalog",
        "ComponentRow",
        "ComponentPage",
        "AutomationPolicyView",
        "WorkerNodeView",
        "ProjectBimLwQueueSummary",
        "AutomationPolicyUpdateRequest",
        "PriorityUpdateResult",
        "ProjectBimLwExecutionCapability",
        "ModelTimeline",
        "ModelVersion",
        "CreatePreviewShareRequest",
        "ExtendPreviewShareRequest",
        "PreviewShare",
        "PublicExchangeRequest",
        "PublicViewerContext",
        "Vector3",
        "ComponentBounds",
        "PreviewComponentSummary",
        "PreviewComponentPage",
        "PropertyItem",
        "PropertyGroup",
        "PreviewComponentProperties",
        "PublicViewerResource",
        "PublicViewerResourceCatalog"
    );

    private static final Map<String, List<String>> NULLABLE_FIELDS = nullableFields();
    private static final Map<String, List<String>> REQUIRED_FIELDS = requiredFields();

    @Bean
    OpenApiCustomizer platformContractOpenApiCustomizer() {
        return PlatformContractOpenApiConfiguration::customize;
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
        Components contractComponents = components;

        addEnum(contractComponents, "AuthState", List.of(
            "AUTHENTICATED", "PHONE_BINDING_REQUIRED", "REGISTRATION_REQUIRED",
            "APPROVAL_PENDING", "REJECTED", "ACCOUNT_DISABLED"
        ));
        addEnum(contractComponents, "DevicePlatform", List.of("WECHAT_MINIPROGRAM"));
        addEnum(contractComponents, "RegistrationState", List.of("PENDING", "APPROVED", "REJECTED"));
        addEnum(contractComponents, "UploadState", List.of("UPLOADING", "SCANNING", "AVAILABLE", "REJECTED"));
        addEnum(contractComponents, "AccessAction", List.of("PREVIEW", "DOWNLOAD"));
        addEnum(contractComponents, "OpenMode", List.of("NATIVE_PREVIEW", "DIRECT_DOWNLOAD", "WEB_HIGH_SPEED"));
        addEnum(contractComponents, "LightweightJobState", List.of("WAITING", "RUNNING", "READY", "FAILED"));
        addEnum(contractComponents, "SystemDirectoryKey", List.of("FIELD_UPLOAD_INBOX"));
        addEnum(contractComponents, "ProjectChangeEventType", List.of(
            "FILE_AVAILABLE", "FILE_UPDATED", "FILE_REMOVED", "DIRECTORY_CHANGED",
            "PERMISSION_CHANGED", "MODEL_STATE_CHANGED"
        ));
        addEnum(contractComponents, "ProjectChangeResourceType", List.of("FILE", "DIRECTORY", "MEMBERSHIP", "MODEL"));
        addEnum(contractComponents, "CollaborationMessageType", List.of("TEXT"));
        addEnum(contractComponents, "CollaborationConversationType", List.of(
            "PROJECT_DISCUSSION", "DIRECT"
        ));
        addEnum(contractComponents, "MobileMessagingErrorCode", List.of(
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
        ));
        addEnum(contractComponents, "MobileNotificationDeliveryState", List.of(
            "DISABLED", "NOT_BOUND", "READY", "UNAVAILABLE"
        ));
        addEnum(contractComponents, "DirectConversationState", List.of(
            "AVAILABLE",
            "SELF",
            "REQUESTER_CHAT_FORBIDDEN",
            "TARGET_CHAT_UNAVAILABLE",
            "EXTERNAL",
            "MEMBER_DISABLED"
        ));
        addEnum(contractComponents, "ViewerAction", List.of(
            "VIEW_MODEL",
            "VIEW_COMPONENT_LIST",
            "VIEW_COMPONENT_PROPERTIES",
            "VIEW_MODEL_DRAWINGS"
        ));
        addEnum(contractComponents, "ViewerArtifactCode", List.of(
            "FRAGMENTS_MODEL",
            "PROPERTIES",
            "RELATIONS",
            "COMPONENT_INDEX",
            "MODEL_METADATA",
            "QUALITY_REPORT",
            "THUMBNAIL_IMAGE",
            "PREVIEW_IMAGE",
            "MANIFEST"
        ));
        addEnum(contractComponents, "StandardMappingStatus", List.of(
            "UNMAPPED", "MAPPED", "AMBIGUOUS"
        ));
        addEnum(contractComponents, "ReadinessLevel", List.of(
            "NOT_READY", "GEOMETRY_READY", "INTERACTIVE_READY"
        ));
        addEnum(contractComponents, "ViewerCapability", List.of(
            "ROTATE", "PAN", "ZOOM", "PICK", "COMPONENT_TREE",
            "COMPONENT_SEARCH", "COMPONENT_PROPERTIES"
        ));
        addGenericEnvelopes(contractComponents);
        addRecursiveMenuChildren(contractComponents);

        RECORD_RESPONSES.forEach(name -> markRecordResponseRequired(contractComponents, name));
        REQUIRED_FIELDS.forEach((name, fields) -> markFieldsRequired(contractComponents, name, fields));
        NULLABLE_FIELDS.forEach((name, fields) -> fields.forEach(field -> markNullable(contractComponents, name, field)));

        components = contractComponents;
        useEnum(components, "WechatExchangeResponse", "authState", "AuthState");
        useEnum(components, "MobileDeviceDto", "platform", "DevicePlatform");
        useEnum(components, "DeviceSessionDto", "platform", "DevicePlatform");
        useEnum(components, "RegistrationDto", "state", "RegistrationState");
        useEnum(components, "EmployeeRegistrationSummaryDto", "state", "RegistrationState");
        useEnum(components, "EmployeeRegistrationDecisionDto", "state", "RegistrationState");
        useEnum(components, "ProjectFileDto", "uploadState", "UploadState");
        useEnum(components, "UploadDto", "state", "UploadState");
        useEnum(components, "CreateFileAccessTicketRequest", "action", "AccessAction");
        useEnum(components, "FileAccessTicketDto", "action", "AccessAction");
        useEnum(components, "ProjectFileDto", "openMode", "OpenMode");
        useEnum(components, "FileAccessTicketDto", "openMode", "OpenMode");
        useEnum(components, "LightweightJobDto", "state", "LightweightJobState");
        useEnum(components, "MobileBimModelDto", "state", "LightweightJobState");
        useEnum(components, "ProjectDirectoryDto", "systemKey", "SystemDirectoryKey");
        useEnum(components, "ProjectChangeDto", "eventType", "ProjectChangeEventType");
        useEnum(components, "ProjectChangeDto", "resourceType", "ProjectChangeResourceType");
        useEnum(components, "Message", "type", "CollaborationMessageType");
        useEnum(components, "ConversationSummary", "type", "CollaborationConversationType");
        useEnum(
            components,
            "MobileMessagingNotificationStatus",
            "deliveryState",
            "MobileNotificationDeliveryState"
        );
        useEnum(
            components,
            "CollaborationProjectMemberDirectoryEntry",
            "directConversationState",
            "DirectConversationState"
        );
        useEnumArray(components, "ViewerLaunch", "allowedActions", "ViewerAction");
        useEnumArray(components, "ViewerSession", "allowedActions", "ViewerAction");
        useEnum(components, "ViewerArtifact", "artifactCode", "ViewerArtifactCode");
        useEnum(
            components,
            "ComponentRow",
            "standardMappingStatus",
            "StandardMappingStatus"
        );
        useEnum(components, "ModelVersion", "readiness", "ReadinessLevel");
        useEnum(components, "PublicViewerContext", "readiness", "ReadinessLevel");
        useEnumArray(
            components, "PublicViewerContext", "capabilities", "ViewerCapability"
        );
        useEnum(components, "PublicViewerResource", "artifactCode", "ViewerArtifactCode");

        restrictString(components, "MobileSessionDto", "tokenType", "Bearer");
        restrictString(components, "MobileViewerLaunchDto", "entryPath", "/mobile-viewer");
    }

    private static void addEnum(Components components, String name, List<String> values) {
        components.addSchemas(name, new StringSchema()._enum(new ArrayList<>(values)));
    }

    private static void addGenericEnvelopes(Components components) {
        ObjectSchema apiResponse = new ObjectSchema();
        apiResponse.addProperty("code", new StringSchema());
        apiResponse.addProperty("message", new StringSchema());
        apiResponse.addProperty("data", new ObjectSchema());
        apiResponse.addProperty("traceId", new StringSchema());
        apiResponse.addProperty("timestamp", new DateTimeSchema());
        apiResponse.setRequired(List.of("code", "message", "data", "traceId", "timestamp"));
        components.addSchemas("ApiResponse", apiResponse);

        ObjectSchema cursorPage = new ObjectSchema();
        cursorPage.addProperty("items", new ArraySchema().items(new ObjectSchema()));
        cursorPage.addProperty("nextCursor", new StringSchema().nullable(true));
        cursorPage.addProperty("hasMore", new BooleanSchema());
        cursorPage.setRequired(List.of("items", "nextCursor", "hasMore"));
        components.addSchemas("CursorPage", cursorPage);
    }

    private static void addRecursiveMenuChildren(Components components) {
        Schema<?> menu = components.getSchemas().get("MenuItemResponse");
        if (menu == null || menu.getProperties() == null || menu.getProperties().containsKey("children")) {
            return;
        }
        menu.addProperty(
            "children",
            new ArraySchema().items(new Schema<>().$ref("#/components/schemas/MenuItemResponse"))
        );
    }

    private static void markRecordResponseRequired(Components components, String schemaName) {
        Schema<?> schema = components.getSchemas().get(schemaName);
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
    }

    private static void markFieldsRequired(
        Components components,
        String schemaName,
        List<String> fields
    ) {
        Schema<?> schema = components.getSchemas().get(schemaName);
        if (schema == null || schema.getProperties() == null) {
            return;
        }
        List<String> present = fields.stream()
            .filter(schema.getProperties()::containsKey)
            .toList();
        schema.setRequired(new ArrayList<>(present));
    }

    private static void markNullable(Components components, String schemaName, String propertyName) {
        Schema<?> property = property(components, schemaName, propertyName);
        if (property == null) {
            return;
        }
        if (property.get$ref() != null) {
            Schema<?> owner = components.getSchemas().get(schemaName);
            owner.getProperties().put(
                propertyName,
                new ComposedSchema()
                    .addAllOfItem(new Schema<>().$ref(property.get$ref()))
                    .nullable(true)
            );
            return;
        }
        property.setNullable(true);
    }

    private static void useEnum(
        Components components,
        String schemaName,
        String propertyName,
        String enumName
    ) {
        Schema<?> owner = components.getSchemas().get(schemaName);
        if (owner == null || owner.getProperties() == null || !owner.getProperties().containsKey(propertyName)) {
            return;
        }
        boolean nullable = Boolean.TRUE.equals(property(components, schemaName, propertyName).getNullable());
        Schema<?> reference = new Schema<>().$ref("#/components/schemas/" + enumName);
        if (nullable) {
            owner.getProperties().put(
                propertyName,
                new ComposedSchema().addAllOfItem(reference).nullable(true)
            );
            return;
        }
        owner.getProperties().put(propertyName, reference);
    }

    private static void useEnumArray(
        Components components,
        String schemaName,
        String propertyName,
        String enumName
    ) {
        Schema<?> current = property(components, schemaName, propertyName);
        if (current instanceof ArraySchema array) {
            array.setItems(new Schema<>().$ref("#/components/schemas/" + enumName));
        }
    }

    private static void restrictString(Components components, String schemaName, String propertyName, String value) {
        Schema<?> owner = components.getSchemas().get(schemaName);
        Schema<?> property = property(components, schemaName, propertyName);
        if (owner != null && owner.getProperties() != null && property != null) {
            StringSchema restricted = new StringSchema()._enum(List.of(value));
            restricted.setNullable(property.getNullable());
            owner.getProperties().put(propertyName, restricted);
        }
    }

    private static Schema<?> property(Components components, String schemaName, String propertyName) {
        Schema<?> owner = components.getSchemas().get(schemaName);
        if (owner == null || owner.getProperties() == null) {
            return null;
        }
        Object property = owner.getProperties().get(propertyName);
        return property instanceof Schema<?> schema ? schema : null;
    }

    private static Map<String, List<String>> nullableFields() {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("MobileDeviceDto", List.of("deviceName", "system"));
        fields.put("WechatExchangeRequest", List.of("phoneCode"));
        fields.put("WechatExchangeResponse", List.of("session", "registrationToken", "registration", "rejectionReason"));
        fields.put("MobileSessionDto", List.of("currentProjectId"));
        fields.put("CreateRegistrationRequest", List.of("nickname", "departmentApplication"));
        fields.put("RegistrationDto", List.of(
            "nickname", "departmentApplication", "rejectionReason", "decidedAt", "statusToken"
        ));
        fields.put("LogoutMobileSessionRequest", List.of("refreshToken", "deviceId"));
        fields.put("UpdateEmployeeProfileRequest", List.of("nickname"));
        fields.put("DeviceSessionDto", List.of("deviceName", "system"));
        fields.put("EmployeeRegistrationSummaryDto", List.of("nickname", "departmentApplication"));
        fields.put("ApproveEmployeeRegistrationRequest", List.of("username"));
        fields.put("EmployeeRegistrationDecisionDto", List.of("employeeId", "rejectionReason"));
        fields.put("RegistrationOptionDto", List.of("code"));
        fields.put("ProjectSummaryResponse", List.of("projectManagerName"));
        fields.put("CurrentUserResponse", List.of(
            "nickname", "avatarUrl", "phoneNumber", "organizationUnitId", "departmentName",
            "positionId", "positionName", "lastLoginAt", "currentProject"
        ));
        fields.put("EmployeeProfileDto", List.of(
            "nickname", "avatarUrl", "phoneNumber", "organizationUnitId", "departmentName",
            "positionId", "positionName", "lastLoginAt", "currentProject"
        ));
        fields.put("ProjectDirectoryDto", List.of("parentDirectoryRef", "systemKey"));
        fields.put("ProjectFilePageDto", List.of("nextCursor"));
        fields.put("UploadDto", List.of("fileId", "rejectionReason"));
        fields.put("LightweightJobDto", List.of("sourceVersionId", "failureMessage"));
        fields.put("MobileBimModelDto", List.of(
            "jobId", "sourceVersionId", "state", "failureMessage", "createdAt", "updatedAt"
        ));
        fields.put("MobileViewerSessionDto", List.of("fileName", "viewerTicket", "returnPath"));
        fields.put("PendingDownloadDto", List.of("webUrl"));
        fields.put("CollaborationProjectMemberDirectoryEntry", List.of(
            "phoneMasked", "unitId", "unitName", "directConversationTargetId"
        ));
        fields.put("ConversationSummary", List.of("counterpart", "lastMessage"));
        fields.put("ConversationListResponse", List.of("nextCursor", "incrementalCursor"));
        fields.put("MessagePage", List.of("olderCursor", "incrementalCursor"));
        fields.put("MentionPage", List.of("olderCursor", "incrementalCursor"));
        fields.put("MobileMessagingInboxResponse", List.of("nextCursor", "incrementalCursor"));
        fields.put("MobileMessagingMentionPage", List.of("olderCursor", "incrementalCursor"));
        fields.put("MobileMessagingNotificationStatus", List.of("reasonCode"));
        fields.put("AuditEvent", List.of("traceId"));
        fields.put("AuditEventPage", List.of("nextCursor"));
        fields.put("ReadyModelPage", List.of("nextCursor"));
        fields.put("ComponentRow", List.of(
            "componentUuid",
            "platformComponentLocator",
            "componentCategory",
            "componentType",
            "floorName",
            "componentLocalCode",
            "sourceNativeId"
        ));
        fields.put("ComponentPage", List.of("filePlatformCode", "nextCursor"));
        fields.put("WorkerNodeView", List.of("currentAttemptHandle"));
        fields.put("ProjectBimLwQueueSummary", List.of(
            "nextManualQueuedAt", "nextAutoQueuedAt"
        ));
        fields.put("ProjectBimLwExecutionCapability", List.of("maxConcurrent"));
        fields.put("ProjectBimLwDashboard", List.of("nextCursor", "executionCapability"));
        fields.put("ProjectBimLwItem", List.of(
            "sourceRevisionId", "sourceChecksum", "modelId", "revisionId",
            "jobId", "phase", "progressBasisPoints", "completedUnits",
            "totalUnits", "loadedBytes", "totalBytes", "progressUpdatedAt",
            "progressStaleAfterMs", "failureCode", "failureSummary",
            "queuePosition", "priorityClass", "requestOrigin",
            "firstQueuedAt", "queuedForSeconds"
        ));
        fields.put("ModelVersion", List.of("readyAt", "share"));
        fields.put("PreviewComponentSummary", List.of(
            "parentComponentRef", "category", "discipline", "floor",
            "externalId", "bounds"
        ));
        fields.put("PreviewComponentPage", List.of("nextCursor"));
        return Map.copyOf(fields);
    }

    private static Map<String, List<String>> requiredFields() {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("ProjectBimLwSummary", List.of(
            "ifcTotal",
            "rvtTotal",
            "ready",
            "queued",
            "running",
            "failed",
            "notLightweighted",
            "sourceNotReady"
        ));
        fields.put("ProjectBimLwItem", List.of(
            "fileId",
            "fileName",
            "sourceFormat",
            "sourceSizeBytes",
            "state",
            "allowedActions"
        ));
        fields.put("ProjectBimLwDashboard", List.of(
            "projectId",
            "summary",
            "items",
            "hasMore",
            "automation",
            "workers",
            "queue"
        ));
        return Map.copyOf(fields);
    }
}
