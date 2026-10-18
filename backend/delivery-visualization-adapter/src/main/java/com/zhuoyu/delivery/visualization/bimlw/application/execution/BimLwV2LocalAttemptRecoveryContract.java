package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;

/** Shared durable evidence contract for a materialized attempt before launch. */
public final class BimLwV2LocalAttemptRecoveryContract {

    public static final String PRELAUNCH_FILE_NAME =
        ".bim-lw-container-recovery-prelaunch.v1";
    private static final Pattern MARKER_HASH = Pattern.compile(
        "sha256:[0-9a-f]{64}"
    );

    private BimLwV2LocalAttemptRecoveryContract() {}

    public static byte[] prelaunchBytes(String cleanupMarkerHash) {
        String marker = Objects.requireNonNull(
            cleanupMarkerHash,
            "cleanupMarkerHash"
        );
        if (!MARKER_HASH.matcher(marker).matches()) {
            throw new IllegalArgumentException(
                "cleanup marker hash is invalid"
            );
        }
        return ("bim-lw-container-recovery-prelaunch-v1\n"
            + "cleanup-marker-hash=" + marker + "\n")
            .getBytes(StandardCharsets.US_ASCII);
    }
}
