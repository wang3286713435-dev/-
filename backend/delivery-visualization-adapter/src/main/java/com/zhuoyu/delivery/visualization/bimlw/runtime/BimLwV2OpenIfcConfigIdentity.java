package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Cross-language identity for the fixed open IFC analysis + Fragments
 * candidate pipeline.
 *
 * <p>The JSON bytes deliberately match the TypeScript worker's sorted,
 * two-space-indented {@code JSON.stringify(...)} output, including the final
 * newline. Changing any fixed pipeline parameter must therefore change this
 * class and its cross-language golden digest together.</p>
 */
public final class BimLwV2OpenIfcConfigIdentity {

    private static final Pattern VERSION = Pattern.compile(
        "^[A-Za-z0-9._+-]{1,64}$"
    );
    private static final Pattern WORKER_BUILD = Pattern.compile(
        "^git-[a-f0-9]{40}$"
    );
    private static final Pattern IMAGE_DIGEST = Pattern.compile(
        "^sha256:[a-f0-9]{64}$"
    );

    private BimLwV2OpenIfcConfigIdentity() {
    }

    public static String configHash(
        String ifcOpenShellVersion,
        String ifcWorkerBuildId,
        String ifcImageDigest
    ) {
        return configHash(ifcOpenShellVersion, ifcWorkerBuildId, ifcImageDigest, false);
    }

    static String compactPropertiesConfigHash(
        String ifcOpenShellVersion,
        String ifcWorkerBuildId,
        String ifcImageDigest
    ) {
        return configHash(ifcOpenShellVersion, ifcWorkerBuildId, ifcImageDigest, true);
    }

    private static String configHash(
        String ifcOpenShellVersion,
        String ifcWorkerBuildId,
        String ifcImageDigest,
        boolean compactProperties
    ) {
        String version = requireVersion(ifcOpenShellVersion);
        String workerBuildId = requireWorkerBuild(ifcWorkerBuildId);
        String imageDigest = requireImageDigest(ifcImageDigest);
        String encoding = compactProperties
            ? "\n  \"propertiesEncoding\": \"COMPACT_SORTED_V1\","
            : "";
        String json = """
            {
              "fragments": {
                "compressed": true,
                "coordinateToOrigin": true,
                "includeRelationNames": true,
                "includeUniqueAttributes": true,
                "packageVersion": "3.4.7",
                "webIfcVersion": "0.0.77"
              },
              "ifcAnalysis": {
                "converter": {
                  "imageDigest": "%s",
                  "name": "IFCOPENSHELL",
                  "version": "%s",
                  "workerBuildId": "%s"
                },
                "manifestSchemaVersion": "bim-lw-ifc-analysis/1",
                "profile": "IFC_OPEN_SHELL_ANALYSIS_V1"
              },
              "preview": {
                "height": 900,
                "renderer": "SOFTWARE_SURFACE_V1",
                "width": 1600
              },%s
              "thumbnail": {
                "height": 512,
                "renderer": "SOFTWARE_SURFACE_V1",
                "width": 512
              }
            }
            """.formatted(imageDigest, version, workerBuildId, encoding);
        return HexFormat.of().formatHex(sha256(json));
    }

    private static String requireVersion(String value) {
        if (!VERSION.matcher(value == null ? "" : value).matches()) {
            throw new IllegalArgumentException(
                "IfcOpenShell version must be immutable"
            );
        }
        return value;
    }

    private static String requireWorkerBuild(String value) {
        if (!WORKER_BUILD.matcher(value == null ? "" : value).matches()) {
            throw new IllegalArgumentException(
                "IfcOpenShell worker build must be immutable"
            );
        }
        return value;
    }

    private static String requireImageDigest(String value) {
        if (!IMAGE_DIGEST.matcher(value == null ? "" : value).matches()) {
            throw new IllegalArgumentException(
                "IfcOpenShell image digest must be immutable"
            );
        }
        return value;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(
                value.getBytes(StandardCharsets.UTF_8)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
