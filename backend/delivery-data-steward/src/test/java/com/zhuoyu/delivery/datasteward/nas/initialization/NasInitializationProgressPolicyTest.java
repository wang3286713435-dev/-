package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import org.junit.jupiter.api.Test;

class NasInitializationProgressPolicyTest {
    @Test
    void acceptsPersistedProgressAndOnlyTheNextPhase() {
        var before = new NasInitializationProgress(10, 6, 2, 1, 1, 3, 0, 100, 10);
        var after = new NasInitializationProgress(12, 7, 3, 2, 2, 3, 0, 120, 20);
        assertThatCode(() -> NasInitializationProgressPolicy.validate(
            NasInitializationPhase.INVENTORY, before, NasInitializationPhase.STABILIZE, after))
            .doesNotThrowAnyException();
    }

    @Test
    void rejectsInventedRegressingOrOutOfBoundsProgressAndUnwiredPublication() {
        var before = new NasInitializationProgress(10, 6, 2, 1, 1, 3, 0, 100, 10);
        for (var invalid : java.util.List.of(
            new NasInitializationProgress(-1, 0, 0, 0, 0, 0, 0, 0, 0),
            new NasInitializationProgress(11, 12, 2, 1, 0, 0, 0, 100, 10),
            new NasInitializationProgress(11, 6, 7, 1, 0, 0, 0, 100, 10),
            new NasInitializationProgress(11, 6, 2, 3, 0, 0, 0, 100, 10),
            new NasInitializationProgress(11, 6, 2, 1, 6, 0, 0, 100, 10),
            new NasInitializationProgress(11, 6, 2, 1, 0, 12, 0, 100, 10),
            new NasInitializationProgress(11, 6, 2, 1, 0, 0, 7, 100, 10),
            new NasInitializationProgress(11, 6, 2, 1, 0, 0, 0, 100, 101),
            new NasInitializationProgress(11, 6, 2, 0, 0, 0, 0, 100, 10))) {
            assertThatThrownBy(() -> NasInitializationProgressPolicy.validate(
                NasInitializationPhase.INVENTORY, before, NasInitializationPhase.INVENTORY, invalid))
                .isInstanceOf(IllegalArgumentException.class);
        }
        for (var phase : java.util.List.of(NasInitializationPhase.DISCOVER,
            NasInitializationPhase.OBJECTIFY, NasInitializationPhase.SWITCH, NasInitializationPhase.HEALTHY)) {
            assertThatThrownBy(() -> NasInitializationProgressPolicy.validate(
                NasInitializationPhase.INVENTORY, before, phase, before))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> NasInitializationProgressPolicy.validate(
            NasInitializationPhase.VERIFY, before, NasInitializationPhase.SWITCH, before))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
