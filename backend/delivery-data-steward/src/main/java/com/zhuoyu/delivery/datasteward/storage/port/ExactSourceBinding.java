package com.zhuoyu.delivery.datasteward.storage.port;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable business identity of one objectified source file. */
public record ExactSourceBinding(
    long projectId,
    long fileId,
    long revisionId,
    long sourceRevisionObjectId,
    long sourceObjectVersionId,
    long storageObjectId,
    String physicalObjectVersionId,
    String checksum,
    long sizeBytes,
    String mimeType,
    String sourceFormat
) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern FORMAT = Pattern.compile("[A-Z0-9]{1,16}");

    public ExactSourceBinding {
        if (projectId <= 0L
            || fileId <= 0L
            || revisionId <= 0L
            || sourceRevisionObjectId <= 0L
            || sourceObjectVersionId <= 0L
            || storageObjectId <= 0L) {
            throw new IllegalArgumentException(
                "exact source binding ids must be positive"
            );
        }
        physicalObjectVersionId = requireText(
            physicalObjectVersionId,
            "physicalObjectVersionId"
        );
        if (physicalObjectVersionId.length() > 255
            || physicalObjectVersionId.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                "physicalObjectVersionId is invalid"
            );
        }
        checksum = normalizeChecksum(checksum);
        if (!SHA256.matcher(checksum).matches()) {
            throw new IllegalArgumentException("checksum must be SHA-256");
        }
        if (sizeBytes <= 0L) {
            throw new IllegalArgumentException("sizeBytes must be positive");
        }
        mimeType = normalizeMimeType(mimeType);
        sourceFormat = requireText(sourceFormat, "sourceFormat")
            .toUpperCase(Locale.ROOT);
        if (!FORMAT.matcher(sourceFormat).matches()) {
            throw new IllegalArgumentException("sourceFormat is invalid");
        }
    }

    @Override
    public String toString() {
        return "ExactSourceBinding[<redacted>]";
    }

    static String normalizeMimeType(String value) {
        String raw = Objects.requireNonNull(value, "mimeType");
        if (raw.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("mimeType is invalid");
        }
        String normalized = requireText(raw, "mimeType")
            .toLowerCase(Locale.ROOT);
        int parameters = normalized.indexOf(';');
        if (parameters >= 0) {
            normalized = normalized.substring(0, parameters).trim();
        }
        if (normalized.isEmpty()
            || normalized.indexOf('/') <= 0) {
            throw new IllegalArgumentException("mimeType is invalid");
        }
        return normalized;
    }

    private static String normalizeChecksum(String value) {
        String normalized = requireText(value, "checksum")
            .toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256:")) {
            normalized = normalized.substring("sha256:".length());
        }
        return normalized;
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
