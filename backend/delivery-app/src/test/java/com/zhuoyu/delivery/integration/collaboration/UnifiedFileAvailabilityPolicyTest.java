package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import org.junit.jupiter.api.Test;

class UnifiedFileAvailabilityPolicyTest {

    @Test void sixOfficeFormatsExposeConversionOnlyAfterObjectification() {
        for (String extension : java.util.List.of("doc","docx","xls","xlsx","ppt","pptx")) {
            assertThat(resolve("SOURCE_ACTIVE","ARCHIVE_ONLY","OBJECT_STORED",0,"fixture."+extension))
                .isEqualTo(FileAvailabilityReason.AVAILABLE);
            assertThat(resolve("SOURCE_ACTIVE","ACTIVE","NAS_ONLY",0,"fixture."+extension))
                .isEqualTo(FileAvailabilityReason.NOT_OBJECTIFIED);
        }
    }

    @Test void archiveOnlyContentCannotBecomePreviewableThroughALegacyMimeLabel() {
        assertThat(resolve("SOURCE_ACTIVE","ARCHIVE_ONLY","OBJECT_STORED",0,"script.pdf","application/pdf"))
            .isEqualTo(FileAvailabilityReason.UNSUPPORTED_PREVIEW);
    }

    @Test
    void uses_authoritative_source_and_object_states_without_file_specific_overrides() {
        assertThat(resolve("SOURCE_MISSING_CONFIRMED", "ACTIVE", "NAS_ONLY", 0, "缺失.pdf"))
            .isEqualTo(FileAvailabilityReason.SOURCE_MISSING_CONFIRMED);
        assertThat(resolve("SOURCE_ACTIVE", "ACTIVE", "NAS_ONLY", 0, "等待.pdf"))
            .isEqualTo(FileAvailabilityReason.NOT_OBJECTIFIED);
        assertThat(resolve("SOURCE_ACTIVE", "ACTIVE", "NAS_ONLY", 1, "处理中.pdf"))
            .isEqualTo(FileAvailabilityReason.PROCESSING);
        assertThat(resolve(
            "SOURCE_MISSING_CONFIRMED", "ACTIVE", "OBJECT_STORED", 0,
            "可用.pdf", "application/pdf"
        ))
            .isEqualTo(FileAvailabilityReason.AVAILABLE);
        assertThat(resolve("SOURCE_ACTIVE", "ACTIVE", "OBJECT_STORED", 0, "模型.rvt"))
            .isEqualTo(FileAvailabilityReason.UNSUPPORTED_PREVIEW);
    }

    private static FileAvailabilityReason resolve(
        String sourceState,
        String processStatus,
        String storageState,
        int queueItems,
        String fileName
    ) {
        return resolve(
            sourceState, processStatus, storageState, queueItems, fileName,
            "application/octet-stream"
        );
    }

    private static FileAvailabilityReason resolve(
        String sourceState,
        String processStatus,
        String storageState,
        int queueItems,
        String fileName,
        String mimeType
    ) {
        return UnifiedFileAvailabilityPolicy.resolve(
            "FILE", sourceState, processStatus, storageState, queueItems, fileName,
            mimeType
        );
    }
}
