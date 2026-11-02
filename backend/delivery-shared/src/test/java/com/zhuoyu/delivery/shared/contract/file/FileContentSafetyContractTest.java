package com.zhuoyu.delivery.shared.contract.file;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Set;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.*;
import org.junit.jupiter.api.Test;

class FileContentSafetyContractTest {
    @Test void knownMalwareNeverRetainsContentDeliveryActions() {
        var access=new ResourceAccess("503",null,"FILE","ACTIVE","OBJECT_STORED",FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.VIEW,FileAction.PREVIEW,FileAction.DOWNLOAD,FileAction.SHARE),1L,
            new ContentSafety(IntegrityState.VERIFIED,ScanState.REJECTED,null));
        assertThat(access.allowedActions()).containsExactly(FileAction.VIEW);
    }
    @Test void resourceAccessExposesVersionedContentSafety() {
        assertThat(Arrays.stream(UnifiedFileDtos.ResourceAccess.class.getRecordComponents()).map(RecordComponent::getName))
            .contains("contentSafety");
    }

    @Test void compatibilityConstructorDefaultsFilesToUnknownAndDirectoriesToNull() {
        assertThat(new ResourceAccess("503",null,"FILE","ACTIVE","OBJECT_STORED",FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.SHARE),1L).contentSafety()).isEqualTo(ContentSafety.unknown());
        assertThat(new ResourceAccess("503",null,"DIRECTORY","ACTIVE",null,FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.VIEW),1L).contentSafety()).isNull();
    }

    @Test void notScannedRemovesOnlySharingAndNeverInternalPreviewOrDownload() {
        for(ScanState scan:Set.of(ScanState.NOT_SCANNED)) {
            var safety=new ContentSafety(IntegrityState.VERIFIED,scan,null);
            var access=new ResourceAccess("503",null,"FILE","ACTIVE","OBJECT_STORED",FileAvailabilityReason.AVAILABLE,
                Set.of(FileAction.VIEW,FileAction.PREVIEW,FileAction.DOWNLOAD,FileAction.SHARE),1L,safety);
            assertThat(access.allowedActions()).containsExactlyInAnyOrder(FileAction.VIEW,FileAction.PREVIEW,FileAction.DOWNLOAD);
            assertThat(access.contentSafety()).isEqualTo(safety);
        }
        assertThat(new ResourceAccess("503",null,"FILE","ACTIVE","OBJECT_STORED",FileAvailabilityReason.AVAILABLE,
            Set.of(FileAction.SHARE),1L).allowedActions()).contains(FileAction.SHARE);
    }
}
