package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class StorageServiceLargeIntakeClientPolicyTest {
    @Test void fullObjectHashBudgetIsBoundedButDoesNotAssumeThirteenGiBFitsInFifteenMinutes() {
        assertThat(StorageService.nasIntakeRemoteCallTimeout(1024)).isEqualTo(Duration.ofMinutes(15));
        assertThat(StorageService.nasIntakeRemoteCallTimeout(13L*1024*1024*1024))
            .isEqualTo(Duration.ofSeconds(13L*1024+60));
        assertThat(StorageService.nasIntakeRemoteCallTimeout(32L*1024*1024*1024))
            .isEqualTo(Duration.ofHours(6));
        assertThatThrownBy(()->StorageService.nasIntakeRemoteCallTimeout(-1))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
