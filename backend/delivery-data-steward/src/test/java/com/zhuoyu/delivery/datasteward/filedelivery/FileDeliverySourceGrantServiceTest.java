package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantPurpose;
import org.junit.jupiter.api.Test;

class FileDeliverySourceGrantServiceTest {

    @Test
    void issuesOnlyTheFileDeliveryPurposeForTheClaimedAttempt() {
        AttemptClaim claim = FileDeliveryWorkerFixtures.claim(null);

        ExactSourceGrantClaim issued = FileDeliverySourceGrantService.claimFor(claim);

        assertThat(issued.attemptId()).isEqualTo(claim.attemptId());
        assertThat(issued.jobId()).isEqualTo(claim.cacheEntryId());
        assertThat(issued.purpose()).isEqualTo(ExactSourceGrantPurpose.FILE_DELIVERY);
    }
}
