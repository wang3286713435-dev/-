package com.zhuoyu.delivery.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SecurityConfigViewerBoundaryContractTest {

    @Test
    void legacyProjectModelPathsAreNotAnonymous() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .doesNotContain("\"/api/visualization-adapter/glandar/model-output/**\"")
            .doesNotContain("\"/Tools/output/model/**\"");
    }

    @Test
    void opaqueViewerAssetCapabilityPathCanLoadEngineSubresourcesWithoutJwt() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source).contains("\"/api/visualization-adapter/viewer-assets/**\"");
    }

    @Test
    void collaborationModelWorkspaceUsesExactRoutesInsteadOfABroadAnonymousWildcard() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("\"/api/collaboration/projects/*/model-files\"")
            .contains("\"/api/collaboration/projects/*/bim-lw/ready-models\"")
            .contains("\"/api/collaboration/projects/*/bim-lw/models/*/versions\"")
            .doesNotContain("\"/api/collaboration/projects/*/models\"")
            .doesNotContain("\"/api/collaboration/projects/*/models:prepare-upload\"")
            .doesNotContain("\"/api/collaboration/projects/*/model-uploads/*/content\"")
            .doesNotContain("\"/api/collaboration/projects/*/model-uploads/*:finalize\"")
            .doesNotContain("\"/api/collaboration/**\"");
    }

    @Test
    void unifiedFileQueriesUseExactReadOnlyRoutesBeforeWorkspaceAuthorization() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("\"/api/collaboration/projects/*/files-v2/root\"")
            .contains("\"/api/collaboration/projects/*/files-v2/search\"")
            .contains("\"/api/collaboration/projects/*/files-v2/directories/*/entries\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*\"")
            .doesNotContain("\"/api/collaboration/projects/*/files-v2/**\"");
    }

    @Test
    void unifiedFileTicketsUseOnlyExactWorkspaceAuthorizedRoutes() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/preview-tickets\"")
            .contains("\"/api/collaboration/projects/*/files-v2/files/*/download-tickets\"")
            .contains(
                "\"/api/collaboration/projects/*/files-v2/files/*/revisions/*/preview-tickets\""
            )
            .contains(
                "\"/api/collaboration/projects/*/files-v2/files/*/revisions/*/download-tickets\""
            )
            .doesNotContain("\"/api/collaboration/projects/*/files-v2/**\"");
    }

    @Test
    void collaborationDeliveryDownloadsUseTheExactWorkspaceAuthorizedRoute() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains(
                "\"/api/collaboration/projects/*/files-v2/files/*/delivery-download-sessions\""
            )
            .doesNotContain("\"/api/collaboration/projects/*/files-v2/**\"");
    }

    @Test
    void publicModelShareAllowsOnlyExchangeRefreshAndOpaqueAssetReads() throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        ));

        assertThat(source)
            .contains("\"/api/public/model-shares/*:exchange\"")
            .contains("\"/api/public/model-share-sessions/*:refresh\"")
            .contains("\"/api/public/model-share-assets/**\"")
            .doesNotContain("\"/api/public/**\"");
    }
}
