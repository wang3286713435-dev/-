package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class ComponentProjectionSeedTest {

    @Test
    void freezesEveryPickableComponentOnceInDeterministicLocalIdOrder() {
        ComponentProjectionSeed seed = new ComponentProjectionSeed(
            "a".repeat(64),
            new ComponentProjectionSeed.PayloadDigests(
                "b".repeat(64),
                "c".repeat(64),
                "d".repeat(64)
            ),
            List.of(
                component(16L, "wall-guid", "Wall", "IfcWall"),
                component(17L, "slab-guid", "Slab", "IfcSlab")
            )
        );

        assertThat(seed.components())
            .extracting(ComponentProjectionSeed.Component::localId)
            .containsExactly(16L, 17L);
        assertThatThrownBy(() -> seed.components().clear())
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new ComponentProjectionSeed(
            "a".repeat(64),
            seed.payloadDigests(),
            List.of(
                component(16L, "wall-guid", "Wall", "IfcWall"),
                component(16L, "other-guid", "Other", "IfcWall")
            )
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("localId");
        assertThatThrownBy(() -> new ComponentProjectionSeed(
            "a".repeat(64),
            seed.payloadDigests(),
            List.of(
                component(17L, "slab-guid", "Slab", "IfcSlab"),
                component(16L, "wall-guid", "Wall", "IfcWall")
            )
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("sorted");
        assertThatThrownBy(() -> new ComponentProjectionSeed(
            "a".repeat(64),
            seed.payloadDigests(),
            List.of(
                component(16L, "shared-guid", "Wall", "IfcWall"),
                component(17L, "shared-guid", "Slab", "IfcSlab")
            )
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("sourceStableId");
    }

    private static ComponentProjectionSeed.Component component(
        long localId,
        String sourceStableId,
        String name,
        String category
    ) {
        return new ComponentProjectionSeed.Component(
            localId,
            sourceStableId,
            name,
            category,
            null,
            null
        );
    }
}
