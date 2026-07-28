package com.zhuoyu.delivery.datasteward.nas.application;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class ObjectFileLogicalDirectoryPathResolver {

    public Optional<String> resolveParent(String logicalPath, List<String> mappingRoots) {
        String normalizedPath = normalizeProviderPath(logicalPath);
        if (normalizedPath.isBlank()) {
            return Optional.empty();
        }

        String relative = longestMatchingRoot(normalizedPath, mappingRoots)
            .map(root -> trimLeadingSlash(normalizedPath.substring(root.length())))
            .orElseGet(() -> looksPhysical(normalizedPath) ? null : trimLeadingSlash(normalizedPath));
        if (relative == null || relative.isBlank()) {
            return Optional.empty();
        }

        List<String> segments = Arrays.stream(relative.split("/"))
            .filter(segment -> !segment.isBlank())
            .toList();
        if (segments.isEmpty() || segments.stream().anyMatch(this::unsafeSegment)) {
            return Optional.empty();
        }
        if (segments.size() == 1) {
            return Optional.of("");
        }
        return Optional.of(String.join("/", segments.subList(0, segments.size() - 1)));
    }

    private Optional<String> longestMatchingRoot(String normalizedPath, List<String> mappingRoots) {
        if (mappingRoots == null) {
            return Optional.empty();
        }
        return mappingRoots.stream()
            .filter(Objects::nonNull)
            .map(this::normalizeProviderPath)
            .filter(root -> !root.isBlank())
            .filter(root -> normalizedPath.equals(root) || normalizedPath.startsWith(root + "/"))
            .max(Comparator.comparingInt(String::length));
    }

    private String normalizeProviderPath(String value) {
        if (value == null) {
            return "";
        }
        String normalized = value.trim().replace('\\', '/');
        if (normalized.regionMatches(true, 0, "nas://", 0, "nas://".length())) {
            normalized = normalized.substring("nas://".length());
            if (!normalized.startsWith("/") && !hasWindowsDrive(normalized)) {
                normalized = "/" + normalized;
            }
        }
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private boolean unsafeSegment(String segment) {
        return ".".equals(segment) || "..".equals(segment) || segment.indexOf('\0') >= 0 || segment.contains(":");
    }

    private boolean looksPhysical(String value) {
        return value.startsWith("/") || value.startsWith("//") || hasWindowsDrive(value);
    }

    private boolean hasWindowsDrive(String value) {
        return value.length() >= 2 && Character.isLetter(value.charAt(0)) && value.charAt(1) == ':';
    }

    private String trimLeadingSlash(String value) {
        String result = value == null ? "" : value;
        while (result.startsWith("/")) {
            result = result.substring(1);
        }
        return result;
    }
}
