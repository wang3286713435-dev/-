package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FileCapabilityPolicyTest {

    private final FileCapabilityPolicy policy = new FileCapabilityPolicy();

    @Test
    void objectStoredFileUsesGrantedFileManagerActionsWithoutProjectWideCutoverGate() {
        FileCapabilityPolicy.Decision decision = policy.decide(new FileCapabilityPolicy.Input(
            true,
            "ACTIVE",
            "OBJECT_STORED",
            "SOURCE_ACTIVE",
            EnumSet.of(
                FileAction.VIEW,
                FileAction.PREVIEW,
                FileAction.DOWNLOAD,
                FileAction.COPY,
                FileAction.MOVE,
                FileAction.RENAME,
                FileAction.TRASH
            )
        ));

        assertThat(decision.allowedActions()).containsExactlyInAnyOrder(
            FileAction.VIEW,
            FileAction.PREVIEW,
            FileAction.DOWNLOAD,
            FileAction.COPY,
            FileAction.MOVE,
            FileAction.RENAME,
            FileAction.TRASH
        );
        assertThat(decision.disabledReason()).isNull();
    }

    @Test
    void nasOnlyFileCanOnlyDownloadWhenItsCurrentSourceBindingIsReadable() {
        Set<FileAction> grants = EnumSet.allOf(FileAction.class);

        FileCapabilityPolicy.Decision readable = policy.decide(new FileCapabilityPolicy.Input(
            true, "ACTIVE", "NAS_ONLY", "SOURCE_ACTIVE", grants));
        FileCapabilityPolicy.Decision missing = policy.decide(new FileCapabilityPolicy.Input(
            true, "ACTIVE", "NAS_ONLY", "SOURCE_UNREADABLE", grants));

        assertThat(readable.allowedActions()).containsExactlyInAnyOrder(FileAction.VIEW, FileAction.DOWNLOAD);
        assertThat(readable.disabledReason()).isEqualTo("文件尚未对象化，仅保留受控下载");
        assertThat(missing.allowedActions()).containsExactly(FileAction.VIEW);
        assertThat(missing.disabledReason()).isEqualTo("源文件当前不可读，请在数据质量中处理");
    }

    @Test
    void objectRepairAndUnregisteredRowsNeverExposeContentOrMutationActions() {
        Set<FileAction> grants = EnumSet.allOf(FileAction.class);

        FileCapabilityPolicy.Decision repair = policy.decide(new FileCapabilityPolicy.Input(
            true, "ACTIVE", "OBJECT_REPAIR_REQUIRED", "SOURCE_ACTIVE", grants));
        FileCapabilityPolicy.Decision unregistered = policy.decide(new FileCapabilityPolicy.Input(
            false, "ACTIVE", "NAS_ONLY", "SOURCE_ACTIVE", grants));

        assertThat(repair.allowedActions()).containsExactly(FileAction.VIEW);
        assertThat(repair.disabledReason()).isEqualTo("对象本体待修复，请在数据质量中处理");
        assertThat(unregistered.allowedActions()).containsExactly(FileAction.VIEW);
        assertThat(unregistered.disabledReason()).isEqualTo("文件尚未登记，请等待扫描入库");
    }

    @Test
    void quarantinedObjectCanOnlyBeViewedOrRestored() {
        FileCapabilityPolicy.Decision decision = policy.decide(new FileCapabilityPolicy.Input(
            true,
            "QUARANTINED",
            "OBJECT_STORED",
            "SOURCE_ACTIVE",
            EnumSet.allOf(FileAction.class)
        ));

        assertThat(decision.allowedActions()).containsExactlyInAnyOrder(FileAction.VIEW, FileAction.RESTORE);
        assertThat(decision.disabledReason()).isEqualTo("文件已在回收站");
    }
}
