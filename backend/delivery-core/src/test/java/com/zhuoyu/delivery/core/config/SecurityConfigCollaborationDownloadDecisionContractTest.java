package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SecurityConfigCollaborationDownloadDecisionContractTest {

    @Test
    void routesOnlyTheTwoPostDownloadDecisionPathsThroughCollaborationAuth() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));
        assertThat(source).contains(
            "\"/api/collaboration/projects/*/files-v2/files/*/download-decisions\"",
            "\"/api/collaboration/projects/*/files-v2/files/*/revisions/*/download-decisions\""
        );
        assertThat(source).doesNotContain(
            "\"/api/collaboration/**\"",
            "\"/api/collaboration/projects/*/files-v2/**\""
        );
    }
}
