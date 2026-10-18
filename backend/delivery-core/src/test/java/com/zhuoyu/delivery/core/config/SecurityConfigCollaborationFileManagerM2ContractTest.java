package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SecurityConfigCollaborationFileManagerM2ContractTest {

    @Test
    void permitsEachWorkspaceSessionM2RouteWithoutOpeningTheWholeFileTree() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/versions\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/versions/uploads\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/revisions/*:switch-current\"")
            .contains("\"/api/collaboration/projects/*/files-v2/directories/*:copy\"")
            .contains("\"/api/collaboration/projects/*/files-v2/batch\"")
            .contains("\"/api/collaboration/projects/*/files-v2/zip-tasks\"")
            .contains("\"/api/collaboration/projects/*/files-v2/tasks/*\"")
            .contains("\"/api/collaboration/projects/*/files-v2/tasks/*:cancel\"")
            .contains("\"/api/collaboration/projects/*/files-v2/zip-tasks/*/download-tickets\"")
            .contains("\"/api/collaboration/projects/*/files-v2/zip-content/*\"")
            .doesNotContain("\"/api/collaboration/projects/*/files-v2/**\"");
    }
}
