package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import org.junit.jupiter.api.Test;

class UnifiedFileDeliveryAvailabilityPolicyTest {

    @Test
    void currentNasReadsAreLocalToTheSelectedResourceAndNeverShared() {
        assertThat(UnifiedFileDeliveryAvailabilityPolicy.allowedActions(
            "NAS_READ_ONLY", FileAvailabilityReason.AVAILABLE, false))
            .containsExactlyInAnyOrder(FileAction.VIEW, FileAction.PREVIEW, FileAction.DOWNLOAD);
        assertThat(UnifiedFileDeliveryAvailabilityPolicy.allowedActions(
            "NAS_READ_ONLY", FileAvailabilityReason.UNSUPPORTED_PREVIEW, false))
            .containsExactlyInAnyOrder(FileAction.VIEW, FileAction.DOWNLOAD);
        assertThat(UnifiedFileDeliveryAvailabilityPolicy.allowedActions(
            "NAS_READ_ONLY", FileAvailabilityReason.AVAILABLE, true)).containsExactly(FileAction.VIEW);
    }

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
