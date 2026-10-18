package com.zhuoyu.delivery.visualization.bimlw.platform.fragments;

import java.util.List;
import java.util.Objects;

/** Storage-neutral result from the restricted ThatOpen Fragments probe. */
public record BimFragmentsProbeResult(
    String schemaVersion,
    String workerBuildId,
    String inputSha256,
    long inputSizeBytes,
    boolean safeMetadataEvidence,
    List<ComponentIdentity> components,
    long triangleCount,
    Bounds bounds
) {
    public BimFragmentsProbeResult {
        schemaVersion = Objects.requireNonNull(schemaVersion, "schemaVersion");
        workerBuildId = Objects.requireNonNull(workerBuildId, "workerBuildId");
        inputSha256 = Objects.requireNonNull(inputSha256, "inputSha256");
        components = List.copyOf(components);
        bounds = Objects.requireNonNull(bounds, "bounds");
    }

    public record ComponentIdentity(
        long localId,
        String sourceStableId,
        String ifcClass
    ) {
        public ComponentIdentity {
            sourceStableId = Objects.requireNonNull(sourceStableId, "sourceStableId");
            ifcClass = Objects.requireNonNull(ifcClass, "ifcClass");
        }
    }

    public record Vector3(double x, double y, double z) {
    }

    public record Bounds(Vector3 minimum, Vector3 maximum) {
        public Bounds {
            minimum = Objects.requireNonNull(minimum, "minimum");
            maximum = Objects.requireNonNull(maximum, "maximum");
        }
    }
}
