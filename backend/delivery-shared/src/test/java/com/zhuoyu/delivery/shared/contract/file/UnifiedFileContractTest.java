package com.zhuoyu.delivery.shared.contract.file;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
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
            UnifiedFileErrorCode.FILE_REVISION_NOT_SWITCHABLE
        );
    }

    @Test
    void derives_one_permission_code_per_canonical_action() {
        assertThat(FileAction.VIEW.permissionCode()).isEqualTo("FILE:VIEW");
        assertThat(FileAction.CREATE_DIR.permissionCode()).isEqualTo("FILE:CREATE_DIR");
        assertThat(FileAction.SWITCH_CURRENT.permissionCode()).isEqualTo("FILE:SWITCH_CURRENT");
        assertThat(FileAction.ZIP.permissionCode()).isEqualTo("FILE:ZIP");
    }
}
