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
}
