package com.zhuoyu.delivery.datasteward.officepreview;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class OfficePreviewSourceTest {
    @Test void officeTaskUsesExistingQueueWithOneExactSource() {
        var source = new OfficePreviewSource(1, 2, 3, "a".repeat(64), 17, "docx");
        var task = OfficePreviewTasks.create(source, "libreoffice-26.8.2/pdf-v1", 5, java.time.Instant.EPOCH);
        assertThat(task.taskType().name()).isEqualTo("OFFICE_PREVIEW");
        assertThat(task.expiresAt()).isNull();
        assertThat(task.items()).singleElement().satisfies(item -> {
            assertThat(item.sourceRevisionId()).isEqualTo(3);
            assertThat(item.sourceChecksum()).isEqualTo(source.checksum());
        });
    }
    @Test void conversionIdentityBindsProjectFileRevisionDigestAndEngine() {
        var source = new OfficePreviewSource(1, 2, 3, "a".repeat(64), 17, ".docx");
        assertThat(source.key("libreoffice-26.8.2/pdf-v1")).hasSize(64)
            .isEqualTo(source.key("libreoffice-26.8.2/pdf-v1"))
            .isNotEqualTo(new OfficePreviewSource(2, 2, 3, "a".repeat(64), 17, "docx").key("libreoffice-26.8.2/pdf-v1"))
            .isNotEqualTo(new OfficePreviewSource(1, 2, 4, "a".repeat(64), 17, "docx").key("libreoffice-26.8.2/pdf-v1"))
            .isNotEqualTo(source.key("libreoffice-26.8.3/pdf-v1"));
        assertThatThrownBy(() -> new OfficePreviewSource(1, 2, 3, "a".repeat(64), 17, "exe"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
