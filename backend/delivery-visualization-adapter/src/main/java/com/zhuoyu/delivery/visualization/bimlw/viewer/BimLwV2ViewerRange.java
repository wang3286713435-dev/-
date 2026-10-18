package com.zhuoyu.delivery.visualization.bimlw.viewer;

import java.util.Optional;

public final class BimLwV2ViewerRange {

    private BimLwV2ViewerRange() {
    }

    public static Optional<Resolved> resolve(String header, long totalLength) {
        if (totalLength <= 0L
            || header == null
            || !header.startsWith("bytes=")
            || header.contains(",")) {
            return Optional.empty();
        }
        String value = header.substring("bytes=".length()).trim();
        try {
            String[] parts = value.split("-", 2);
            if (parts.length != 2) {
                return Optional.empty();
            }
            if (parts[0].isBlank()) {
                long suffixLength = Long.parseLong(parts[1]);
                if (suffixLength <= 0L) {
                    return Optional.empty();
                }
                long length = Math.min(suffixLength, totalLength);
                return Optional.of(new Resolved(totalLength - length, length));
            }
            long start = Long.parseLong(parts[0]);
            long end = parts[1].isBlank()
                ? totalLength - 1L
                : Math.min(Long.parseLong(parts[1]), totalLength - 1L);
            if (start < 0L || start >= totalLength || end < start) {
                return Optional.empty();
            }
            return Optional.of(new Resolved(start, end - start + 1L));
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }

    public record Resolved(long offset, long length) {
        public Resolved {
            if (offset < 0L || length <= 0L) {
                throw new IllegalArgumentException("range must be positive");
            }
        }
    }
}
