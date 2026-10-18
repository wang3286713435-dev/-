package com.zhuoyu.delivery.collaboration.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ProviderSubjectHasherTest {

    @Test
    void hashesProviderTenantAndSubjectWithPrivateHmacPepper() {
        ProviderSubjectHasher hasher = new ProviderSubjectHasher("test-private-pepper");

        String first = hasher.hash("WECOM", "corp-1", "employee-7");
        String second = hasher.hash("WECOM", "corp-1", "employee-7");

        assertThat(first).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(second).isEqualTo(first);
        assertThat(first).doesNotContain("employee-7");
        assertThat(hasher.hash("WECOM", "corp-2", "employee-7")).isNotEqualTo(first);
    }

    @Test
    void failsClosedAtRequestTimeWhenSubjectPepperIsMissing() {
        ProviderSubjectHasher hasher = new ProviderSubjectHasher("");

        assertThatThrownBy(() -> hasher.hash("WECOM", "corp-1", "employee-7"))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("COLLABORATION_IDENTITY_NOT_CONFIGURED");
                assertThat(exception.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            });
    }
}
