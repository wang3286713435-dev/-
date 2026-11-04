package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import java.util.Locale;
import java.util.Set;

final class UnifiedFileAvailabilityPolicy {

    private static final Set<String> TRUSTED_PREVIEW_MIME_TYPES = Set.of(
        "application/pdf",
        "text/plain"
    );

    private UnifiedFileAvailabilityPolicy() {
    }

    static FileAvailabilityReason resolve(
        String resourceType,
        String sourceState,
        String processStatus,
        String storageState,
        int activeQueueItems,
        String fileName,
        String mimeType
    ) {
        if ("DIRECTORY".equalsIgnoreCase(resourceType)) {
            return FileAvailabilityReason.AVAILABLE;
        }
        if ("OBJECT_STORED".equalsIgnoreCase(storageState)) {
            // This exposes the controlled asynchronous conversion action, not a ready PDF claim.
            if (com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService.supports(fileName))
                return FileAvailabilityReason.AVAILABLE;
            if ("ARCHIVE_ONLY".equalsIgnoreCase(processStatus)) return FileAvailabilityReason.UNSUPPORTED_PREVIEW;
            return supportsNativePreview(fileName, mimeType)
                ? FileAvailabilityReason.AVAILABLE
                : FileAvailabilityReason.UNSUPPORTED_PREVIEW;
        }
        if ("SOURCE_MISSING_CONFIRMED".equalsIgnoreCase(sourceState)
            || "SOURCE_RETIRED".equalsIgnoreCase(sourceState)) {
            return FileAvailabilityReason.SOURCE_MISSING_CONFIRMED;
        }
        if (activeQueueItems > 0 || isProcessing(processStatus)) {
            return FileAvailabilityReason.PROCESSING;
        }
        return FileAvailabilityReason.NOT_OBJECTIFIED;
    }

    private static boolean supportsNativePreview(String fileName, String mimeType) {
        String normalizedMime = normalize(mimeType);
        if (normalizedMime.startsWith("image/")
            || TRUSTED_PREVIEW_MIME_TYPES.contains(normalizedMime)) {
            return true;
        }
        return false;
    }

    private static boolean isProcessing(String value) {
        return Set.of("PENDING", "PROCESSING", "RUNNING", "QUEUED", "MIGRATING", "VERIFYING")
            .contains(normalize(value).toUpperCase(Locale.ROOT));
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
