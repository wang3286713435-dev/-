package com.zhuoyu.delivery.visualization.bimlw.application.binding;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.util.Objects;

/**
 * Derives both manifest binding input and independent semantic expectations
 * from the same transactionally locked DataHub execution context. No value is
 * copied back from a Worker-authored manifest.
 */
public final class BimLwV2AttemptTargetMapper {

    private static final String IFC_OPEN_SOURCE_PROVIDER = "IFC_OPEN_SOURCE";
    private static final String FRAGMENTS_CONVERTER = "THAT_OPEN_FRAGMENTS";

    public MappedTargets map(BimLwV2AttemptContext context) {
        BimLwV2AttemptContext safe = Objects.requireNonNull(
            context,
            "context"
        );
        BimProfile profile = profile(safe.desiredProfile());
        BimLwV2DesiredTarget desired = Objects.requireNonNull(
            safe.desiredTarget(),
            "context.desiredTarget"
        );

        BimArtifactManifestV2.Binding binding =
            new BimArtifactManifestV2.Binding(
                Long.toString(safe.projectId()),
                Long.toString(safe.modelId()),
                safe.canonicalAssetUuid(),
                Long.toString(safe.fileId()),
                Long.toString(safe.revisionId())
            );
        BimArtifactManifestV2.Source source =
            new BimArtifactManifestV2.Source(
                Long.toString(safe.sourceObjectVersionId()),
                Long.toString(safe.sourceStorageObjectId()),
                safe.sourcePhysicalObjectVersionId(),
                safe.sourceChecksum(),
                safe.sourceSizeBytes()
            );
        BimArtifactManifestV2.Converter converter =
            new BimArtifactManifestV2.Converter(
                converterName(safe.providerId()),
                desired.converterVersion(),
                desired.workerBuildId()
            );

        BimLwV2ManifestBinder.CanonicalTarget canonical =
            new BimLwV2ManifestBinder.CanonicalTarget(
                binding.projectId(),
                binding.modelId(),
                binding.canonicalAssetUuid(),
                binding.fileId(),
                binding.revisionId(),
                source.sourceObjectVersionId(),
                source.storageObjectId(),
                source.physicalObjectVersionId(),
                source.checksum(),
                source.sizeBytes()
            );
        BimLwV2ManifestBinder.DesiredTarget manifestTarget =
            new BimLwV2ManifestBinder.DesiredTarget(
                profile,
                safe.packageSchemaVersion(),
                converter.name(),
                converter.version(),
                converter.workerBuildId(),
                desired.configDigest()
            );
        BimArtifactSemanticValidator.ExpectedTarget semanticTarget =
            new BimArtifactSemanticValidator.ExpectedTarget(
                binding,
                source,
                converter,
                desired.configDigest()
            );
        return new MappedTargets(
            canonical,
            manifestTarget,
            semanticTarget
        );
    }

    private static BimProfile profile(String desiredProfile) {
        if (!BimProfile.BIM_VIEW.name().equals(desiredProfile)) {
            throw new IllegalArgumentException(
                "BIM-LW desired profile is unsupported"
            );
        }
        return BimProfile.BIM_VIEW;
    }

    private static String converterName(String providerId) {
        if (!IFC_OPEN_SOURCE_PROVIDER.equals(providerId)) {
            throw new IllegalArgumentException(
                "BIM-LW provider is unsupported"
            );
        }
        return FRAGMENTS_CONVERTER;
    }

    public record MappedTargets(
        BimLwV2ManifestBinder.CanonicalTarget canonicalTarget,
        BimLwV2ManifestBinder.DesiredTarget desiredTarget,
        BimArtifactSemanticValidator.ExpectedTarget expectedTarget
    ) {
        public MappedTargets {
            canonicalTarget = Objects.requireNonNull(
                canonicalTarget,
                "canonicalTarget"
            );
            desiredTarget = Objects.requireNonNull(
                desiredTarget,
                "desiredTarget"
            );
            expectedTarget = Objects.requireNonNull(
                expectedTarget,
                "expectedTarget"
            );
        }
    }
}
