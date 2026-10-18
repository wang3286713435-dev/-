package com.zhuoyu.delivery.visualization.bimlw.artifact;

import java.util.Objects;
import java.util.regex.Pattern;

public record BimArtifactExpectedSource(
    String checksum,
    long sizeBytes
) {

    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    public BimArtifactExpectedSource {
        checksum = Objects.requireNonNull(checksum, "checksum").trim();
        if (!SHA_256.matcher(checksum).matches()) {
            throw new IllegalArgumentException("source checksum must be lowercase SHA-256");
        }
        if (sizeBytes < 1) {
            throw new IllegalArgumentException("source size must be positive");
        }
    }
}
