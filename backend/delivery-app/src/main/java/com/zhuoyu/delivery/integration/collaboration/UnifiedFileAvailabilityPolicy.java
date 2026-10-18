package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import java.util.Locale;
import java.util.Set;

final class UnifiedFileAvailabilityPolicy {

    private static final Set<String> NATIVE_PREVIEW_EXTENSIONS = Set.of(
        "bmp", "doc", "docx", "gif", "heic", "heif", "jpeg", "jpg", "pdf",
        "png", "ppt", "pptx", "svg", "webp", "xls", "xlsx"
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
        if (normalizedMime.startsWith("image/") || "application/pdf".equals(normalizedMime)) {
            return true;
        }
        String normalizedName = normalize(fileName);
        int separator = normalizedName.lastIndexOf('.');
        return separator >= 0
            && separator < normalizedName.length() - 1
            && NATIVE_PREVIEW_EXTENSIONS.contains(normalizedName.substring(separator + 1));
    }

    private static boolean isProcessing(String value) {
        return Set.of("PENDING", "PROCESSING", "RUNNING", "QUEUED", "MIGRATING", "VERIFYING")
            .contains(normalize(value).toUpperCase(Locale.ROOT));
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
