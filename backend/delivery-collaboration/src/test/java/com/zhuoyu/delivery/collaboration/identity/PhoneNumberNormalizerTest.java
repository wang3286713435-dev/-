package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class PhoneNumberNormalizerTest {

    @Test
    void normalizesCoreAndTencentChinaMobileToSameCanonicalValue() {
        PhoneNumberNormalizer normalizer = new PhoneNumberNormalizer();

        assertThat(normalizer.normalizeCorePhone("138 0013 8000")).isEqualTo("+8613800138000");
        assertThat(normalizer.normalizeCorePhone("+86-13800138000")).isEqualTo("+8613800138000");
        assertThat(normalizer.normalizeTencentPhone("13800138000", "86"))
            .isEqualTo("+8613800138000");
    }

    @Test
    void rejectsAmbiguousOrMalformedPhoneInsteadOfGuessing() {
        PhoneNumberNormalizer normalizer = new PhoneNumberNormalizer();

        assertThatThrownBy(() -> normalizer.normalizeTencentPhone("123", "86"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLABORATION_WECHAT_PHONE_REJECTED");
    }
}
