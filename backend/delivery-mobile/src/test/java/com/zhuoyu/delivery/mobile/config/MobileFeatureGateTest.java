package com.zhuoyu.delivery.mobile.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class MobileFeatureGateTest {

    @Test
    void allExternallyVisibleMobileCapabilitiesDefaultToFailClosed() {
        MobileFeatureProperties properties = new MobileFeatureProperties();
        MobileFeatureGate gate = new MobileFeatureGate(properties);

        assertThat(properties.getDevelopmentPasswordLogin().isEnabled()).isFalse();
        assertThatThrownBy(gate::requireMobile).isInstanceOf(BusinessException.class);
        assertThatThrownBy(gate::requireRegistration).isInstanceOf(BusinessException.class);
        assertThatThrownBy(gate::requireUpload).isInstanceOf(BusinessException.class);
        assertThatThrownBy(gate::requireViewer).isInstanceOf(BusinessException.class);
    }
}
