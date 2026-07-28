package com.zhuoyu.delivery.datasteward.nas.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ObjectFileLogicalDirectoryPathResolverTest {

    private final ObjectFileLogicalDirectoryPathResolver resolver = new ObjectFileLogicalDirectoryPathResolver();

    @Test
    void derivesParentFromLongestMatchingNasMapping() {
        assertThat(resolver.resolveParent(
            "nas:///mounted/projects/503/模型/结构/model.ifc",
            List.of("/mounted/projects", "/mounted/projects/503")
        )).contains("模型/结构");
    }

    @Test
    void acceptsAlreadyRelativeLogicalPath() {
        assertThat(resolver.resolveParent("交付资料/图纸/a.pdf", List.of()))
            .contains("交付资料/图纸");
        assertThat(resolver.resolveParent("root.ifc", List.of())).contains("");
    }

    @Test
    void normalizesWindowsSeparatorsWithoutLeakingPhysicalRoot() {
        assertThat(resolver.resolveParent(
            "Z:\\projects\\504\\BIM\\model.rvt",
            List.of("Z:\\projects\\504")
        )).contains("BIM");
    }

    @Test
    void rejectsUnmappedPhysicalAndTraversalPaths() {
        assertThat(resolver.resolveParent("/unmapped/private/model.ifc", List.of("/mounted/projects/503")))
            .isEmpty();
        assertThat(resolver.resolveParent("safe/../escape/model.ifc", List.of()))
            .isEmpty();
    }
}
