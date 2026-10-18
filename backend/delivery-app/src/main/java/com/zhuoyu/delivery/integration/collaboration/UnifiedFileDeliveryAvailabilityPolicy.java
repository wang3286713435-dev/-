package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import java.util.EnumSet;
import java.util.Set;

final class UnifiedFileDeliveryAvailabilityPolicy {

    private UnifiedFileDeliveryAvailabilityPolicy() {
    }

    static Set<FileAction> allowedActions(
        String storageState,
        FileAvailabilityReason availabilityReason,
        boolean fixedRevisionReadable
    ) {
        EnumSet<FileAction> actions = EnumSet.of(FileAction.VIEW);
        if ("OBJECT_STORED".equals(storageState) && fixedRevisionReadable) {
            actions.add(FileAction.DOWNLOAD);
            actions.add(FileAction.SHARE);
            if (availabilityReason != FileAvailabilityReason.UNSUPPORTED_PREVIEW) {
                actions.add(FileAction.PREVIEW);
            }
        }
        return Set.copyOf(actions);
    }
}
