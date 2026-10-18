package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ComponentProjectionQueryEngineTest {

    @Test
    void searchesOnlyApprovedFieldsAndPaginatesInStableLocalIdOrder() {
        ComponentProjectionSnapshot snapshot = snapshot();
        ComponentProjectionQueryEngine engine = engine();

        ComponentProjectionPage first = engine.query(
            snapshot,
            new ComponentProjectionQuery("level 1", 1, null)
        );

        assertThat(first.items())
            .extracting(ComponentProjectionSnapshot.Component::localId)
            .containsExactly(16L);
        assertThat(first.hasMore()).isTrue();
        assertThat(first.total()).isEqualTo(2L);
        assertThat(first.nextCursor()).startsWith("bimcompcur_");
        assertThat(first.nextCursor()).matches("[A-Za-z0-9_-]+");

        ComponentProjectionPage second = engine.query(
            snapshot,
            new ComponentProjectionQuery(" LEVEL 1 ", 1, first.nextCursor())
        );
        assertThat(second.items())
            .extracting(ComponentProjectionSnapshot.Component::localId)
            .containsExactly(18L);
        assertThat(second.hasMore()).isFalse();
        assertThat(second.nextCursor()).isNull();

        assertThat(engine.query(
            snapshot,
            new ComponentProjectionQuery("private-stable-guid", 10, null)
        ).items()).isEmpty();
    }

    @Test
    void cursorReplayAcrossDigestVersionQueryOrLocatorMappingFailsClosed() {
        ComponentProjectionQueryEngine engine = engine();
        ComponentProjectionSnapshot original = snapshot();
        String cursor = engine.query(
            original,
            new ComponentProjectionQuery("level 1", 1, null)
        ).nextCursor();

        assertInvalidCursor(() -> engine.query(
            original,
            new ComponentProjectionQuery("ifcwall", 1, cursor)
        ));
        assertInvalidCursor(() -> engine.query(
            new ComponentProjectionSnapshot(
                "e".repeat(64),
                original.projectionVersion(),
                original.payloadDigests(),
                original.components()
            ),
            new ComponentProjectionQuery("level 1", 1, cursor)
        ));
        assertInvalidCursor(() -> engine.query(
            new ComponentProjectionSnapshot(
                original.artifactSetDigest(),
                "component-projection/2",
                original.payloadDigests(),
                original.components()
            ),
            new ComponentProjectionQuery("level 1", 1, cursor)
        ));
        ComponentProjectionSnapshot changedMapping = new ComponentProjectionBuilder()
            .build(
                new ComponentProjectionSeed(
                    original.artifactSetDigest(),
                    original.payloadDigests(),
                    original.components().stream()
                        .map(component -> new ComponentProjectionSeed.Component(
                            component.localId(),
                            component.sourceStableId(),
                            component.name(),
                            component.category(),
                            component.type(),
                            component.floor()
                        ))
                        .toList()
                ),
                original.projectionVersion(),
                Map.of(16L, "CT-IFC-001/CHANGED")
            );
        assertInvalidCursor(() -> engine.query(
            changedMapping,
            new ComponentProjectionQuery("level 1", 1, cursor)
        ));
        String tampered = cursor.substring(0, cursor.length() - 1)
            + (cursor.endsWith("A") ? "B" : "A");
        assertInvalidCursor(() -> engine.query(
            original,
            new ComponentProjectionQuery("level 1", 1, tampered)
        ));
    }

    @Test
    void searchesNameFloorCategoryTypeAndExternalLocatorButNotNativeIdentity() {
        ComponentProjectionQueryEngine engine = engine();
        ComponentProjectionSnapshot snapshot = snapshot();

        for (String allowed : List.of(
            "basic wall",
            "level 1",
            "ifcwall",
            "wal_std",
            "ct-ifc-001/c00016"
        )) {
            assertThat(engine.query(
                snapshot,
                new ComponentProjectionQuery(allowed, 10, null)
            ).items()).extracting(ComponentProjectionSnapshot.Component::localId)
                .contains(16L);
        }
        assertThat(engine.query(
            snapshot,
            new ComponentProjectionQuery("wall-guid", 10, null)
        ).items()).isEmpty();
        assertThat(engine.query(
            snapshot,
            new ComponentProjectionQuery("18", 10, null)
        ).items()).isEmpty();
    }

    @Test
    void rejectsAnUnboundedCursorBeforeAttemptingToDecodeIt() {
        assertThatThrownBy(() -> new ComponentProjectionQuery(
            "",
            50,
            "x".repeat(4097)
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("cursor is too long");
    }

    private static void assertInvalidCursor(Runnable action) {
        assertThatThrownBy(action::run)
            .isInstanceOf(ComponentProjectionCursorException.class)
            .hasMessage("BIM_LW_COMPONENT_CURSOR_INVALID");
    }

    private static ComponentProjectionQueryEngine engine() {
        return new ComponentProjectionQueryEngine(
            new ComponentProjectionCursorCodec(
                "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)
            )
        );
    }

    private static ComponentProjectionSnapshot snapshot() {
        ComponentProjectionSeed base = ComponentProjectionBuilderTest.seed();
        ComponentProjectionSeed seed = new ComponentProjectionSeed(
            base.artifactSetDigest(),
            base.payloadDigests(),
            List.of(
                base.components().get(0),
                base.components().get(1),
                new ComponentProjectionSeed.Component(
                    18L,
                    "private-stable-guid",
                    "Door",
                    "IfcDoor",
                    "Single",
                    "Level 1"
                )
            )
        );
        return new ComponentProjectionBuilder().build(
            seed,
            "component-projection/1",
            Map.of(16L, "CT-IFC-001/C00016")
        );
    }
}
