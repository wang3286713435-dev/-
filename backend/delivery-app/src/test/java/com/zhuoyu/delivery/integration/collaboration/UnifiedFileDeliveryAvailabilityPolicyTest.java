package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import org.junit.jupiter.api.Test;

class UnifiedFileDeliveryAvailabilityPolicyTest {

    @Test
    void objectStoredWithoutFixedRevisionDoesNotAdvertiseContentActions() {
        assertThat(UnifiedFileDeliveryAvailabilityPolicy.allowedActions(
            "OBJECT_STORED",
            FileAvailabilityReason.AVAILABLE,
            false
        )).containsExactly(FileAction.VIEW);
    }

    @Test
    void objectStoredWithFixedRevisionAdvertisesContentActions() {
        assertThat(UnifiedFileDeliveryAvailabilityPolicy.allowedActions(
            "OBJECT_STORED",
            FileAvailabilityReason.AVAILABLE,
            true
        )).containsExactlyInAnyOrder(
            FileAction.VIEW,
            FileAction.PREVIEW,
            FileAction.DOWNLOAD,
            FileAction.SHARE
        );
    }
}
