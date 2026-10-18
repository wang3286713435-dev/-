package com.zhuoyu.delivery.shared.preview;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FilePreviewPolicyTest {

    @Test
    void executableAndScriptExtensionsRemainDownloadOnly() {
        for (String extension : new String[]{"exe", "apk", "dmg", "bat", "cmd", "sh"}) {
            PreviewDecision decision = FilePreviewPolicy.decide(
                extension,
                "DOCUMENT"
            );

            assertThat(decision.previewStatus()).isEqualTo("UNSUPPORTED");
            assertThat(decision.previewMode()).isIn("NONE", "DOWNLOAD_ONLY");
            assertThat(decision.previewAvailable()).isFalse();
            assertThat(decision.downloadOnly()).isTrue();
        }
    }
}
