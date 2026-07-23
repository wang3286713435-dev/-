package com.zhuoyu.delivery.mobile.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.mobile.api.MobileDtos.DeviceSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.WechatExchangeRequest;
import jakarta.validation.Validation;
import java.lang.reflect.RecordComponent;
import org.junit.jupiter.api.Test;

class MobileDtoValidationTest {

    @Test
    void exchangeRequiresDeviceInsteadOfAllowingServiceNullPointer() {
        try (var validatorFactory = Validation.buildDefaultValidatorFactory()) {
            var violations = validatorFactory.getValidator().validate(
                new WechatExchangeRequest("one-use-code", null, null)
            );

            assertThat(violations)
                .extracting(violation -> violation.getPropertyPath().toString())
                .contains("device");
        }
    }

    @Test
    void deviceSessionPublishesSharedDevicePlatformEnum() {
        Class<?> platformType = java.util.Arrays.stream(DeviceSessionDto.class.getRecordComponents())
            .filter(component -> component.getName().equals("platform"))
            .map(RecordComponent::getType)
            .findFirst()
            .orElseThrow();

        assertThat(platformType).isEqualTo(DevicePlatform.class);
    }
}
