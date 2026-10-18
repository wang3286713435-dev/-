package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class LegacyDirectoryProjectionTest {

    @Test
    void deepLegacyFileCreatesBrowsableAncestorsBelowTheProjectRoot() {
        var directories = LegacyDirectoryProjection.project(
            List.of("/Volumes/company/Project-A"),
            List.of("/Volumes/company/Project-A/01_文件收发/图纸/建筑/设计说明.pdf")
        );

        assertThat(directories)
            .extracting(LegacyDirectoryProjection.DirectoryPath::relativePath)
            .containsExactly("01_文件收发", "01_文件收发/图纸", "01_文件收发/图纸/建筑");
        assertThat(directories.getFirst().parentRelativePath()).isEmpty();
    }

    @Test
    void traversalSegmentsCannotCreatePartialVirtualDirectories() {
        var directories = LegacyDirectoryProjection.project(
            List.of("/Volumes/company/Project-A"),
            List.of("/Volumes/company/Project-A/资料/../其他项目/secret.pdf")
        );

        assertThat(directories).isEmpty();
    }
}
