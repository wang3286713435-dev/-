package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimWorkerNodeActivationMaintenanceConfigurationTest {

    @Test
    void remainsDisabledByDefault() {
        assertThat(new BimWorkerNodeActivationMaintenanceProperties().isEnabled())
            .isFalse();
    }

    @Test
    void enabledMaintenanceRequiresEveryExactFenceAndOperator() {
        var properties = new BimWorkerNodeActivationMaintenanceProperties();
        properties.setEnabled(true);

        assertThatThrownBy(properties::validateEnabledTarget)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("exact node fence");
    }
}
