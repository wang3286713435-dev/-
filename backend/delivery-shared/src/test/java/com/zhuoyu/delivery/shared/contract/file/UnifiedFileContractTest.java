package com.zhuoyu.delivery.shared.contract.file;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class UnifiedFileContractTest {

    @Test
    void exposes_stable_opaque_resource_ids_and_canonical_actions() {
        Set<String> componentNames = Arrays.stream(UnifiedFileDtos.ResourceIdentity.class.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());

        assertThat(componentNames).containsExactlyInAnyOrder(
            "directoryId",
            "parentId",
            "fileId",
            "revisionId",
            "trashEntryId",
            "copyTaskId",
            "zipTaskId",
            "uploadSessionId"
        );
        assertThat(Arrays.stream(UnifiedFileDtos.ResourceIdentity.class.getRecordComponents())
            .map(RecordComponent::getType))
            .allMatch(String.class::equals);
        assertThat(FileAction.values()).containsExactly(
            FileAction.VIEW,
            FileAction.PREVIEW,
            FileAction.DOWNLOAD,
            FileAction.CREATE_DIR,
            FileAction.UPLOAD,
            FileAction.UPLOAD_VERSION,
            FileAction.COPY,
            FileAction.MOVE,
            FileAction.RENAME,
            FileAction.SWITCH_CURRENT,
            FileAction.TRASH,
            FileAction.RESTORE,
            FileAction.SHARE,
            FileAction.ZIP
        );
        assertThat(FileAvailabilityReason.values()).containsExactly(
            FileAvailabilityReason.AVAILABLE,
            FileAvailabilityReason.SOURCE_MISSING_CONFIRMED,
            FileAvailabilityReason.NOT_OBJECTIFIED,
            FileAvailabilityReason.PROCESSING,
            FileAvailabilityReason.RECYCLED,
            FileAvailabilityReason.ACCESS_REVOKED,
            FileAvailabilityReason.UNSUPPORTED_PREVIEW
        );
    }

    @Test
    void freezes_non_disclosing_file_error_codes() {
        assertThat(UnifiedFileErrorCode.values()).containsExactly(
            UnifiedFileErrorCode.FILE_RESOURCE_NOT_FOUND,
            UnifiedFileErrorCode.FILE_ACCESS_CONTEXT_INVALID,
            UnifiedFileErrorCode.FILE_ACTION_FORBIDDEN,
            UnifiedFileErrorCode.FILE_DIRECTORY_BINDING_MISSING,
            UnifiedFileErrorCode.FILE_TARGET_NAME_CONFLICT,
            UnifiedFileErrorCode.FILE_DIRECTORY_CYCLE,
            UnifiedFileErrorCode.FILE_REVISION_CONFLICT,
            UnifiedFileErrorCode.FILE_TASK_QUOTA_EXCEEDED,
            UnifiedFileErrorCode.FILE_SCAN_REJECTED,
            UnifiedFileErrorCode.FILE_RESOURCE_TRASHED,
            UnifiedFileErrorCode.FILE_REVISION_NOT_SWITCHABLE,
            UnifiedFileErrorCode.FILE_NOT_OBJECTIFIED,
            UnifiedFileErrorCode.FILE_OBJECT_REPAIR_REQUIRED,
            UnifiedFileErrorCode.FILE_ACCESS_TICKET_EXPIRED,
            UnifiedFileErrorCode.FILE_ACCESS_TARGET_CHANGED,
            UnifiedFileErrorCode.FILE_CONCURRENT_MODIFICATION,
            UnifiedFileErrorCode.FILE_IDEMPOTENCY_CONFLICT,
            UnifiedFileErrorCode.FILE_UPLOAD_SESSION_NOT_FOUND,
            UnifiedFileErrorCode.FILE_UPLOAD_SESSION_STATE_INVALID,
            UnifiedFileErrorCode.FILE_UPLOAD_PART_INVALID,
            UnifiedFileErrorCode.FILE_UPLOAD_CONFLICT_DECISION_INVALID,
            UnifiedFileErrorCode.FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT,
            UnifiedFileErrorCode.FILE_TRASH_ENTRY_NOT_FOUND,
            UnifiedFileErrorCode.FILE_VERSION_UPLOAD_TARGET_CHANGED,
            UnifiedFileErrorCode.FILE_TASK_NOT_FOUND,
            UnifiedFileErrorCode.FILE_TASK_STATE_INVALID,
            UnifiedFileErrorCode.FILE_ZIP_SOURCE_INVALID,
            UnifiedFileErrorCode.FILE_ZIP_NOT_READY,
            UnifiedFileErrorCode.FILE_THUMBNAIL_NOT_READY,
            UnifiedFileErrorCode.FILE_THUMBNAIL_NOT_AVAILABLE,
            UnifiedFileErrorCode.FILE_THUMBNAIL_VERSION_CHANGED,
            UnifiedFileErrorCode.FILE_THUMBNAIL_TICKET_INVALID
        );
    }

    @Test
    void freezes_collaboration_command_contract_without_internal_locations() {
        assertThat(recordFields(UnifiedFileCommandDtos.CreateDirectoryRequest.class))
            .containsExactlyInAnyOrder("parentDirectoryId", "name", "expectedParentRowVersion");
        assertThat(recordFields(UnifiedFileCommandDtos.RenameRequest.class))
            .containsExactlyInAnyOrder("name", "expectedRowVersion");
        assertThat(recordFields(UnifiedFileCommandDtos.MoveRequest.class))
            .containsExactlyInAnyOrder(
                "targetDirectoryId", "expectedRowVersion", "expectedTargetRowVersion"
            );
        assertThat(recordFields(UnifiedFileCommandDtos.CopyFileRequest.class))
            .containsExactlyInAnyOrder(
                "targetDirectoryId", "targetName", "expectedSourceRowVersion",
                "expectedTargetRowVersion"
            );
        assertThat(recordFields(UnifiedFileCommandDtos.CommandResult.class))
            .containsExactlyInAnyOrder("projectId", "action", "resource", "name", "state");
        assertThat(recordFields(UnifiedFileCommandDtos.CommandResult.class))
            .doesNotContain("fileInternalId", "directoryInternalId", "nasPath", "bucket", "objectKey");
        assertThat(recordFields(UnifiedFileCommandDtos.TrashEntry.class))
            .doesNotContain("fileInternalId", "directoryInternalId", "originalPath", "storageUri");
    }

    @Test
    void freezes_resumable_upload_and_project_change_contracts() {
        assertThat(recordFields(UnifiedFileCommandDtos.PrepareUploadRequest.class))
            .containsExactly("entries");
        assertThat(recordFields(UnifiedFileCommandDtos.PrepareUploadEntry.class))
            .containsExactlyInAnyOrder(
                "targetDirectoryId", "expectedTargetRowVersion", "requestedRelativePath",
                "originalName", "contentType", "declaredSizeBytes", "declaredChecksum"
            );
        assertThat(recordFields(UnifiedFileCommandDtos.UploadSession.class))
            .containsExactlyInAnyOrder("sessionId", "projectId", "state", "expiresAt", "entries");
        assertThat(recordFields(UnifiedFileCommandDtos.ProjectChange.class))
            .containsExactlyInAnyOrder("cursor", "eventType", "resourceType", "occurredAt");
        assertThat(recordFields(UnifiedFileCommandDtos.ProjectChange.class))
            .doesNotContain("eventId", "resourceId", "databaseId", "path");
    }

    @Test
    void freezes_advanced_file_manager_contracts_without_internal_locations() {
        assertThat(recordFields(UnifiedFileCommandDtos.FileVersionPage.class))
            .containsExactlyInAnyOrder(
                "projectId", "fileId", "currentRevisionId", "fileRowVersion", "items"
            );
        assertThat(recordFields(UnifiedFileCommandDtos.FileVersion.class))
            .containsExactlyInAnyOrder(
                "revisionId", "revisionNumber", "versionLabel", "originalName",
                "contentType", "sizeBytes", "checksum", "status", "uploadedAt",
                "processedAt", "current"
            )
            .doesNotContain("objectVersionId", "storageObjectId", "bucket", "objectKey");
        assertThat(recordFields(UnifiedFileCommandDtos.BatchCommandItemResult.class))
            .containsExactlyInAnyOrder(
                "itemOrdinal", "resourceType", "resourceId", "state", "errorCode",
                "message", "result"
            );
        assertThat(recordFields(UnifiedFileCommandDtos.FileTask.class))
            .containsExactlyInAnyOrder(
                "projectId", "taskId", "taskType", "state", "totalItems",
                "completedItems", "failedItems", "totalBytes", "completedBytes",
                "cancellable", "expiresAt", "rowVersion", "action", "items", "failures"
            )
            .doesNotContain("storageObjectId", "bucket", "objectKey", "nasPath");
        assertThat(recordFields(UnifiedFileCommandDtos.ZipDownloadTicket.class))
            .containsExactlyInAnyOrder(
                "projectId", "zipTaskId", "contentPath", "expiresAt", "rangeSupported"
            )
            .doesNotContain("bucket", "objectKey", "storageUri", "nasPath");
    }

    @Test
    void derives_one_permission_code_per_canonical_action() {
        assertThat(FileAction.VIEW.permissionCode()).isEqualTo("FILE:VIEW");
        assertThat(FileAction.CREATE_DIR.permissionCode()).isEqualTo("FILE:CREATE_DIR");
        assertThat(FileAction.SWITCH_CURRENT.permissionCode()).isEqualTo("FILE:SWITCH_CURRENT");
        assertThat(FileAction.SHARE.permissionCode()).isEqualTo("FILE:SHARE");
        assertThat(FileAction.ZIP.permissionCode()).isEqualTo("FILE:ZIP");
    }

    @Test
    void freezes_cursor_paged_read_contract_for_directory_and_project_search() {
        assertThat(FileSearchScope.values()).containsExactly(
            FileSearchScope.CURRENT_DIRECTORY,
            FileSearchScope.DESCENDANTS,
            FileSearchScope.PROJECT
        );
        assertThat(FileSearchMatchType.values()).containsExactly(
            FileSearchMatchType.NAME,
            FileSearchMatchType.FILE_ID,
            FileSearchMatchType.ASSET_UUID,
            FileSearchMatchType.OPAQUE_FILE_ID,
            FileSearchMatchType.PLATFORM_ASSET_CODE
        );
        assertThat(FileDirectoryIdentityMode.values()).containsExactly(
            FileDirectoryIdentityMode.CANONICAL,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );

        UnifiedFileDtos.ResourceIdentity identity = new UnifiedFileDtos.ResourceIdentity(
            "ldh_opaque",
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
        UnifiedFileDtos.ResourceAccess access = new UnifiedFileDtos.ResourceAccess(
            "503",
            identity,
            "DIRECTORY",
            "ACTIVE",
            "OBJECT_STORED",
            Set.of(FileAction.VIEW)
        );
        UnifiedFileDtos.BrowserEntry entry = new UnifiedFileDtos.BrowserEntry(
            access,
            "01_图纸",
            null,
            null,
            null,
            null,
            null,
            true,
            null
        );
        UnifiedFileDtos.BrowserPage page = new UnifiedFileDtos.BrowserPage(
            "503",
            "ldh_opaque",
            access,
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(new UnifiedFileDtos.Breadcrumb("ldh_opaque", "项目根目录")),
            List.of(entry),
            "cursor_opaque",
            true,
            51L
        );

        assertThat(page.identityMode()).isEqualTo(FileDirectoryIdentityMode.LEGACY_HYBRID);
        assertThat(page.currentDirectoryAccess()).isSameAs(access);
        assertThat(access.availabilityReason()).isEqualTo(FileAvailabilityReason.AVAILABLE);
        assertThat(page.items()).containsExactly(entry);
        assertThat(page.nextCursor()).isEqualTo("cursor_opaque");
        assertThat(page.hasMore()).isTrue();
        assertThat(page.total()).isEqualTo(51L);
        assertThat(recordFields(UnifiedFileDtos.BrowserEntry.class))
            .contains("platformAssetCode", "matchType", "matchedValue", "breadcrumbs");
    }

    @Test
    void freezes_safe_file_detail_without_storage_or_path_fields() {
        Set<String> detailFields = Arrays.stream(UnifiedFileDtos.FileDetail.class.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());

        assertThat(detailFields).containsExactlyInAnyOrder(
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
            "modelState",
            "thumbnail"
        );
        assertThat(recordFields(UnifiedFileDtos.ThumbnailSummary.class))
            .containsExactlyInAnyOrder(
                "source", "revisionId", "contentType", "width", "height", "updatedAt"
            )
            .doesNotContain(
                "storageObjectId", "sourceObjectVersionId", "bucket", "objectKey",
                "nasPath", "storageUri", "checksum"
            );
        assertThat(recordFields(UnifiedFileDtos.ThumbnailAccessTicket.class))
            .containsExactlyInAnyOrder(
                "projectId", "fileId", "revisionId", "contentType", "contentPath", "expiresAt"
            )
            .doesNotContain(
                "storageObjectId", "sourceObjectVersionId", "bucket", "objectKey",
                "nasPath", "storageUri", "checksum"
            );
        assertThat(detailFields).doesNotContain(
            "storageUri",
            "bucket",
            "objectKey",
            "nasPath",
            "checksum"
        );
    }

    @Test
    void freezes_short_lived_opaque_file_access_ticket_without_storage_location() {
        Set<String> ticketFields = Arrays.stream(
                UnifiedFileDtos.FileAccessTicket.class.getRecordComponents()
            )
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());

        assertThat(ticketFields).containsExactlyInAnyOrder(
            "projectId",
            "fileId",
            "revisionId",
            "action",
            "contentPath",
            "expiresAt",
            "rangeSupported"
        );
        assertThat(ticketFields).doesNotContain(
            "storageUri",
            "bucket",
            "objectKey",
            "nasPath",
            "checksum",
            "workspaceToken"
        );

        UnifiedFileDtos.FileAccessTicket ticket = new UnifiedFileDtos.FileAccessTicket(
            "503",
            "lfh_opaque",
            "lrh_opaque",
            FileAction.PREVIEW,
            "/api/collaboration/asset-content/opaque",
            "2026-07-24T10:05:00Z",
            true
        );
        assertThat(ticket.action()).isEqualTo(FileAction.PREVIEW);
        assertThat(ticket.contentPath()).startsWith("/");
        assertThat(ticket.rangeSupported()).isTrue();
    }

    private static Set<String> recordFields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());
    }
}
