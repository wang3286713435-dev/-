package com.zhuoyu.delivery.visualization.bimlw.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StableComponentSourceKeyTest {

    @Test
    void sourceKeyAndPermanentPlatformUuidRemainSeparateTypes() {
        StableComponentSourceKey sourceKey = new StableComponentSourceKey(
            71L,
            ComponentSourceSystem.REVIT_UNIQUE_ID,
            "8f0d5a63-72c2-4d4a-a291"
        );
        ComponentUuid componentUuid = new ComponentUuid(
            UUID.fromString("75fc1d47-da52-4737-9491-b8a825a4e2d0")
        );

        assertThat(sourceKey.sourceStableId()).isEqualTo("8f0d5a63-72c2-4d4a-a291");
        assertThat(componentUuid.toString()).isEqualTo("75fc1d47-da52-4737-9491-b8a825a4e2d0");
        assertThat(Arrays.stream(StableComponentSourceKey.class.getRecordComponents())
            .map(component -> component.getName().toLowerCase()))
            .noneMatch(name -> name.contains("revision") || name.contains("provider"));
    }

    @Test
    void blankSourceIdentityIsRejected() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new StableComponentSourceKey(
                71L,
                ComponentSourceSystem.IFC_GLOBAL_ID,
                " "
            ));
    }

    @Test
    void sourceIdentityPreservesCaseAndRejectsUnsafeOrOversizedValues() {
        StableComponentSourceKey key = new StableComponentSourceKey(
            71L,
            ComponentSourceSystem.IFC_GLOBAL_ID,
            "AbC123"
        );

        assertThat(key.sourceStableId()).isEqualTo("AbC123");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new StableComponentSourceKey(
                71L,
                ComponentSourceSystem.IFC_GLOBAL_ID,
                "unsafe\nvalue"
            ));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new StableComponentSourceKey(
                71L,
                ComponentSourceSystem.IFC_GLOBAL_ID,
                "x".repeat(513)
            ));
    }
}
