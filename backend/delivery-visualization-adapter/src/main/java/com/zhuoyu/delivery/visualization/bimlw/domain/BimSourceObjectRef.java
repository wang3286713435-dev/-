package com.zhuoyu.delivery.visualization.bimlw.domain;

import java.util.Locale;
import java.util.regex.Pattern;

public record BimSourceObjectRef(
    long sourceObjectVersionId,
    String checksum,
    long sizeBytes
) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public BimSourceObjectRef {
        if (sourceObjectVersionId <= 0) {
            throw new IllegalArgumentException("sourceObjectVersionId must be positive");
        }
        checksum = normalizeChecksum(checksum);
        if (sizeBytes <= 0) {
            throw new IllegalArgumentException("sizeBytes must be positive");
        }
    }

    private static String normalizeChecksum(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("checksum must not be blank");
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("sha256:")) {
            normalized = normalized.substring("sha256:".length());
        }
        if (!SHA256.matcher(normalized).matches()) {
            throw new IllegalArgumentException("checksum must be a SHA-256 value");
        }
        return normalized;
    }
}
