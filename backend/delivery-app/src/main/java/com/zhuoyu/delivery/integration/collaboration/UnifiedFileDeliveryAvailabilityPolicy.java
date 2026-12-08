package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

final class UnifiedFileDeliveryAvailabilityPolicy {

    private UnifiedFileDeliveryAvailabilityPolicy() {
    }

    static String extension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static boolean nasPreviewSupported(String name) {
        String extension = extension(name);
        return !extension.isEmpty() && (OfficePreviewService.supports(name)
            || Set.of("pdf", "png", "jpg", "jpeg", "gif", "webp").contains(extension));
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
        if ("NAS_READ_ONLY".equals(storageState) && !fixedRevisionReadable
            && (availabilityReason == FileAvailabilityReason.AVAILABLE
                || availabilityReason == FileAvailabilityReason.UNSUPPORTED_PREVIEW)) {
            actions.add(FileAction.DOWNLOAD);
            if (availabilityReason == FileAvailabilityReason.AVAILABLE) {
                actions.add(FileAction.PREVIEW);
            }
        }
        return Set.copyOf(actions);
    }
}
