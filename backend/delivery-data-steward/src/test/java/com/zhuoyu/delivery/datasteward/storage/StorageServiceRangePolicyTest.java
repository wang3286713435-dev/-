package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class StorageServiceRangePolicyTest {

    @Test
    void acceptsOnlyTheExactLedgerLength() {
        assertThatCode(() -> StorageService.requireExpectedTotalLength(1024L, 1024L))
            .doesNotThrowAnyException();

        assertThatThrownBy(() -> StorageService.requireExpectedTotalLength(1024L, 1025L))
            .isInstanceOfSatisfying(BusinessException.class,
                exception -> org.assertj.core.api.Assertions.assertThat(exception.getCode())
                    .isEqualTo("ASSET_OBJECT_NOT_READABLE"));
    }

    @Test
    void rejectsMissingOrEmptyLengthEvidence() {
        assertThatThrownBy(() -> StorageService.requireExpectedTotalLength(null, 1024L))
            .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> StorageService.requireExpectedTotalLength(1024L, 0L))
            .isInstanceOf(BusinessException.class);
    }
}
