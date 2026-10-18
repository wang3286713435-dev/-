package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;

/** Explicit non-root host identity and the complete Podman host environment. */
public record BimFragmentsProbeHostRuntimeIdentity(
    long effectiveUserId,
    long effectiveGroupId,
    Path home,
    Path xdgRuntimeDirectory
) {

    private static final long MAX_POSIX_ID = 2_147_483_647L;

    public BimFragmentsProbeHostRuntimeIdentity {
        try {
            if (
                effectiveUserId <= 0L
                    || effectiveUserId > MAX_POSIX_ID
                    || effectiveGroupId <= 0L
                    || effectiveGroupId > MAX_POSIX_ID
                    || home == null
                    || xdgRuntimeDirectory == null
                    || !Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isDirectory(
                        xdgRuntimeDirectory,
                        LinkOption.NOFOLLOW_LINKS
                    )
            ) {
                throw failure();
            }
            home = home.toRealPath();
            xdgRuntimeDirectory = xdgRuntimeDirectory.toRealPath();
            if (
                unsafe(home.toString())
                    || unsafe(xdgRuntimeDirectory.toString())
            ) {
                throw failure();
            }
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure();
        }
    }

    public String containerUser() {
        return effectiveUserId + ":" + effectiveGroupId;
    }

    public Map<String, String> environment() {
        return Map.of(
            "HOME",
            home.toString(),
            "XDG_RUNTIME_DIR",
            xdgRuntimeDirectory.toString()
        );
    }

    private static boolean unsafe(String value) {
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0;
    }

    private static BimFragmentsProbeRuntimeException failure() {
        return new BimFragmentsProbeRuntimeException(
            "BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID"
        );
    }
}
