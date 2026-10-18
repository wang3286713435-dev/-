package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ComponentProjectionBuilderTest {

    @Test
    void joinsOnlyExternallySuppliedPlatformLocatorsIntoAnImmutableSnapshot() {
        ComponentProjectionSeed seed = seed();

        ComponentProjectionSnapshot snapshot = new ComponentProjectionBuilder()
            .build(seed, "component-projection/1", Map.of(16L, "CT-IFC-001/C00016"));

        assertThat(snapshot.artifactSetDigest()).isEqualTo("a".repeat(64));
        assertThat(snapshot.projectionVersion()).isEqualTo("component-projection/1");
        assertThat(snapshot.payloadDigests()).isEqualTo(seed.payloadDigests());
        assertThat(snapshot.components()).containsExactly(
            new ComponentProjectionSnapshot.Component(
                16L,
                "wall-guid",
                "Basic Wall",
                "IfcWall",
                "WAL_STD",
                "Level 1",
                "CT-IFC-001/C00016"
            ),
            new ComponentProjectionSnapshot.Component(
                17L,
                "slab-guid",
                "Slab",
                "IfcSlab",
                null,
                null,
                null
            )
        );
        assertThatThrownBy(() -> snapshot.components().clear())
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsAPlatformLocatorForAComponentOutsideTheValidatedSeed() {
        assertThatThrownBy(() -> new ComponentProjectionBuilder().build(
            seed(),
            "component-projection/1",
            Map.of(99L, "CT-IFC-001/C00099")
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("validated component");
    }

    @Test
    void snapshotConstructorAlsoCanonicalizesComponentOrder() {
        ComponentProjectionSnapshot built = new ComponentProjectionBuilder()
            .build(seed(), "component-projection/1", Map.of());

        ComponentProjectionSnapshot direct = new ComponentProjectionSnapshot(
            built.artifactSetDigest(),
            built.projectionVersion(),
            built.payloadDigests(),
            List.of(built.components().get(1), built.components().get(0))
        );

        assertThat(direct.components())
            .extracting(ComponentProjectionSnapshot.Component::localId)
            .containsExactly(16L, 17L);
    }

    @Test
    void snapshotConstructorRejectsAnEmptyProjection() {
        ComponentProjectionSeed seed = seed();

        assertThatThrownBy(() -> new ComponentProjectionSnapshot(
            seed.artifactSetDigest(),
            "component-projection/1",
            seed.payloadDigests(),
            List.of()
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("components must not be empty");
    }

    @Test
    void rejectsDuplicateExternallySuppliedPlatformLocators() {
        assertThatThrownBy(() -> new ComponentProjectionBuilder().build(
            seed(),
            "component-projection/1",
            Map.of(
                16L, "CT-IFC-001/C00016",
                17L, "CT-IFC-001/C00016"
            )
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("platform locator must be unique");
    }

    @Test
    void snapshotCannotBeConstructedWithDuplicatePlatformLocators() {
        ComponentProjectionSnapshot built = new ComponentProjectionBuilder()
            .build(seed(), "component-projection/1", Map.of());
        ComponentProjectionSnapshot.Component first = built.components().get(0);
        ComponentProjectionSnapshot.Component second = built.components().get(1);

        assertThatThrownBy(() -> new ComponentProjectionSnapshot(
            built.artifactSetDigest(),
            built.projectionVersion(),
            built.payloadDigests(),
            List.of(
                withLocator(first, "CT-IFC-001/C00016"),
                withLocator(second, "CT-IFC-001/C00016")
            )
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("platformLocator must be unique");
    }

    private static ComponentProjectionSnapshot.Component withLocator(
        ComponentProjectionSnapshot.Component component,
        String locator
    ) {
        return new ComponentProjectionSnapshot.Component(
            component.localId(),
            component.sourceStableId(),
            component.name(),
            component.category(),
            component.type(),
            component.floor(),
            locator
        );
    }

    static ComponentProjectionSeed seed() {
        return new ComponentProjectionSeed(
            "a".repeat(64),
            new ComponentProjectionSeed.PayloadDigests(
                "b".repeat(64),
                "c".repeat(64),
                "d".repeat(64)
            ),
            List.of(
                new ComponentProjectionSeed.Component(
                    16L,
                    "wall-guid",
                    "Basic Wall",
                    "IfcWall",
                    "WAL_STD",
                    "Level 1"
                ),
                new ComponentProjectionSeed.Component(
                    17L,
                    "slab-guid",
                    "Slab",
                    "IfcSlab",
                    null,
                    null
                )
            )
        );
    }
}
