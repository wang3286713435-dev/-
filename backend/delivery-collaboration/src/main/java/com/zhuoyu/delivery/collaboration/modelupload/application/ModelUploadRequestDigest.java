package com.zhuoyu.delivery.collaboration.modelupload.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
public final class ModelUploadRequestDigest {

    public String digest(CanonicalRequest request) {
        String canonical = field(normalizeRequired(request.operationKind()))
            + field(number(request.projectId()))
            + field(number(request.modelId()))
            + field(number(request.targetFileId()))
            + field(normalizeOptional(request.modelName()))
            + field(number(request.sectionNodeId()))
            + field(normalizeOptional(request.remark()))
            + field(normalizeRequired(request.originalName()))
            + field(normalizeRequired(request.contentType()).toLowerCase(Locale.ROOT))
            + field(Long.toString(request.sizeBytes()))
            + field(normalizeChecksum(request.checksum()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static String field(String value) {
        return value == null ? "-1:" : value.length() + ":" + value;
    }

    private static String number(Long value) {
        return value == null ? null : Long.toString(value);
    }

    private static String normalizeRequired(String value) {
        return value == null ? null : value.trim();
    }

    private static String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private static String normalizeChecksum(String value) {
        String normalized = normalizeOptional(value);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring(7) : normalized;
    }

    public record CanonicalRequest(
        String operationKind,
        Long projectId,
        Long modelId,
        Long targetFileId,
        String modelName,
        Long sectionNodeId,
        String remark,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum
    ) {
    }
}
