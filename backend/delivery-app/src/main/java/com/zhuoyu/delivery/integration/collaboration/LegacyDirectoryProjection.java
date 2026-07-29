package com.zhuoyu.delivery.integration.collaboration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class LegacyDirectoryProjection {

    private LegacyDirectoryProjection() {
    }

    static List<DirectoryPath> project(List<String> projectRoots, List<String> logicalPaths) {
        List<String> roots = projectRoots.stream()
            .map(LegacyDirectoryProjection::normalize)
            .filter(path -> !path.isBlank())
            .sorted(Comparator.comparingInt(String::length).reversed())
            .toList();
        Map<String, DirectoryPath> projected = new LinkedHashMap<>();
        for (String rawLogicalPath : logicalPaths) {
            String logicalPath = normalize(rawLogicalPath);
            String relativeFilePath = relativeToMappedRoot(roots, logicalPath);
            if (relativeFilePath == null || relativeFilePath.isBlank()) {
                continue;
            }
            int separator = relativeFilePath.lastIndexOf('/');
            if (separator <= 0) {
                continue;
            }
            String parentPath = relativeFilePath.substring(0, separator);
            String[] segments = parentPath.split("/");
            if (java.util.Arrays.stream(segments)
                .anyMatch(segment -> segment.isBlank()
                    || ".".equals(segment)
                    || "..".equals(segment))) {
                continue;
            }
            String current = "";
            for (String segment : segments) {
                String parent = current;
                current = current.isEmpty() ? segment : current + "/" + segment;
                projected.putIfAbsent(current, new DirectoryPath(current, parent, segment));
            }
        }
        return projected.values().stream()
            .sorted(Comparator.comparing(DirectoryPath::relativePath))
            .toList();
    }

    private static String relativeToMappedRoot(List<String> roots, String logicalPath) {
        for (String root : roots) {
            if (logicalPath.equals(root)) {
                return "";
            }
            if (logicalPath.startsWith(root + "/")) {
                return logicalPath.substring(root.length() + 1);
            }
        }
        return null;
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.trim().replace('\\', '/').replaceAll("/+", "/");
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    record DirectoryPath(String relativePath, String parentRelativePath, String displayName) {
    }
}
