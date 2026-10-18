package com.zhuoyu.delivery.visualization.bimlw.artifact;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import java.util.List;
import java.util.Objects;

public record VerifiedBimArtifactPackage(
    String manifestSchemaVersion,
    BimProfile profile,
    String publicationState,
    VerifiedManifest manifest,
    VerifiedSource source,
    VerifiedConverter converter,
    VerifiedConfig config,
    VerifiedComponentCoverage componentCoverage,
    List<VerifiedArtifact> artifacts
) {

    public VerifiedBimArtifactPackage {
        manifestSchemaVersion = Objects.requireNonNull(
            manifestSchemaVersion,
            "manifestSchemaVersion"
        );
        profile = Objects.requireNonNull(profile, "profile");
        publicationState = Objects.requireNonNull(publicationState, "publicationState");
        manifest = Objects.requireNonNull(manifest, "manifest");
        source = Objects.requireNonNull(source, "source");
        converter = Objects.requireNonNull(converter, "converter");
        config = Objects.requireNonNull(config, "config");
        componentCoverage = Objects.requireNonNull(
            componentCoverage,
            "componentCoverage"
        );
        artifacts = List.copyOf(artifacts);
    }

    public boolean platformBindingRequired() {
        return true;
    }

    public record VerifiedManifest(String checksum, long sizeBytes) {
    }

    public record VerifiedSource(
        String format,
        String ifcSchema,
        String checksum,
        long sizeBytes
    ) {
    }

    public record VerifiedConverter(
        String name,
        String version,
        String webIfcVersion,
        String workerBuildId
    ) {
    }

    public record VerifiedConfig(String hash) {
    }

    public record VerifiedComponentCoverage(
        boolean complete,
        long sourceGeometryComponents,
        long expectedGeometryComponents,
        long mappedGeometryComponents,
        long excludedNonPickableComponents,
        String exclusionPolicy,
        String evidenceSource
    ) {
    }

    public record VerifiedArtifact(
        BimOutputSlot slot,
        String relativePath,
        String mimeType,
        String checksum,
        long sizeBytes
    ) {
    }
}
