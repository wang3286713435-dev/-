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
            FileAction.ZIP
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
            UnifiedFileErrorCode.FILE_ACCESS_TARGET_CHANGED
        );
    }

    @Test
    void derives_one_permission_code_per_canonical_action() {
        assertThat(FileAction.VIEW.permissionCode()).isEqualTo("FILE:VIEW");
        assertThat(FileAction.CREATE_DIR.permissionCode()).isEqualTo("FILE:CREATE_DIR");
        assertThat(FileAction.SWITCH_CURRENT.permissionCode()).isEqualTo("FILE:SWITCH_CURRENT");
        assertThat(FileAction.ZIP.permissionCode()).isEqualTo("FILE:ZIP");
    }

    @Test
    void freezes_cursor_paged_read_contract_for_directory_and_project_search() {
        assertThat(FileSearchScope.values()).containsExactly(
            FileSearchScope.CURRENT_DIRECTORY,
            FileSearchScope.DESCENDANTS,
            FileSearchScope.PROJECT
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
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(new UnifiedFileDtos.Breadcrumb("ldh_opaque", "项目根目录")),
            List.of(entry),
            "cursor_opaque",
            true,
            51L
        );

        assertThat(page.identityMode()).isEqualTo(FileDirectoryIdentityMode.LEGACY_HYBRID);
        assertThat(page.items()).containsExactly(entry);
        assertThat(page.nextCursor()).isEqualTo("cursor_opaque");
        assertThat(page.hasMore()).isTrue();
        assertThat(page.total()).isEqualTo(51L);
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
            "modelState"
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
}
