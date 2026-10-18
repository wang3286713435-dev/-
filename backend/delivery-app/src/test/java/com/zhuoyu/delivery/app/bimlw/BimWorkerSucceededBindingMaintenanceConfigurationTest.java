package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimWorkerSucceededBindingMaintenanceConfigurationTest {

    @Test
    void remainsDisabledByDefault() {
        var properties = new BimWorkerSucceededBindingMaintenanceProperties();

        assertThat(properties.isEnabled()).isFalse();
    }

    @Test
    void enabledMaintenanceRequiresEveryFenceAndASha256IdempotencyKey() {
        var properties = new BimWorkerSucceededBindingMaintenanceProperties();
        properties.setEnabled(true);

        assertThatThrownBy(properties::validateEnabledTarget)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("exact binding fence");
    }
}
