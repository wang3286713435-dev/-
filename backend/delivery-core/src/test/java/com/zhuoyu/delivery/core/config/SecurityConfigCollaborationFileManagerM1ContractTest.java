package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SecurityConfigCollaborationFileManagerM1ContractTest {

    @Test
    void permitsEachWorkspaceSessionCommandRouteWithoutOpeningTheWholeFileTree() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("\"/api/collaboration/projects/*/files-v2/trash\"")
            .contains("\"/api/collaboration/projects/*/files-v2/changes\"")
            .contains("\"/api/collaboration/projects/*/files-v2/directories\"")
            .contains("\"/api/collaboration/projects/*/files-v2/directories/*/name\"")
            .contains("\"/api/collaboration/projects/*/files-v2/directories/*:move\"")
            .contains("\"/api/collaboration/projects/*/files-v2/directories/*:trash\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/name\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*:move\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*:copy\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*:trash\"")
            .contains("\"/api/collaboration/projects/*/files-v2/trash/*:restore\"")
            .contains("\"/api/collaboration/projects/*/files-v2/uploads\"")
            .contains("\"/api/collaboration/projects/*/files-v2/uploads/*\"")
            .contains("\"/api/collaboration/projects/*/files-v2/uploads/*/entries/*/parts/*\"")
            .contains("\"/api/collaboration/projects/*/files-v2/uploads/*/entries/*:finalize\"")
            .contains("\"/api/collaboration/projects/*/files-v2/uploads/*/entries/*:conflict\"")
            .contains("\"/api/collaboration/projects/*/files-v2/uploads/*:*\"")
            .doesNotContain("\"/api/collaboration/projects/*/files-v2/**\"");
    }
}
