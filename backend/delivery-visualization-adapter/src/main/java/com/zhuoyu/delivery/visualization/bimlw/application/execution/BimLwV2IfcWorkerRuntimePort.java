package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Narrow provider-neutral IFC runtime contract. Implementations receive local
 * paths and immutable model identity only; they receive no database, object
 * store, NAS, or credential capability.
 */
public interface BimLwV2IfcWorkerRuntimePort {

    CandidateResult execute(Command command);

    record Command(
        Path sourcePath,
        Path outputRoot,
        ModelIdentity modelIdentity,
        BimLwV2DesiredTarget desiredTarget,
        BimLwV2AttemptOwnershipProbe ownershipProbe,
        BimLwV2SourceMaterializationPort.LocalSourceIdentity localSourceIdentity,
        BimLwV2ContainerExecutionScope executionScope
    ) {

        public Command {
            sourcePath = Objects.requireNonNull(sourcePath, "sourcePath");
            outputRoot = Objects.requireNonNull(outputRoot, "outputRoot");
            modelIdentity = Objects.requireNonNull(
                modelIdentity,
                "modelIdentity"
            );
            desiredTarget = Objects.requireNonNull(
                desiredTarget,
                "desiredTarget"
            );
            ownershipProbe = Objects.requireNonNull(
                ownershipProbe,
                "ownershipProbe"
            );
            localSourceIdentity = Objects.requireNonNull(
                localSourceIdentity,
                "localSourceIdentity"
            );
            executionScope = Objects.requireNonNull(
                executionScope,
                "executionScope"
            );
        }

        @Override
        public String toString() {
            return "Command[sourcePath=<redacted>, outputRoot=<redacted>"
                + ", modelIdentity=<redacted>"
                + ", desiredTarget=<redacted>"
                + ", ownershipProbe=<redacted>"
                + ", localSourceIdentity=<redacted>"
                + ", executionScope=<redacted>]";
        }
    }

    record ModelIdentity(
        long projectId,
        long modelId,
        long fileId,
        String canonicalAssetUuid,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType
    ) {

        public ModelIdentity {
            canonicalAssetUuid = requireText(
                canonicalAssetUuid,
                "canonicalAssetUuid"
            );
            sourceChecksum = requireText(
                sourceChecksum,
                "sourceChecksum"
            );
            sourceMimeType = requireText(
                sourceMimeType,
                "sourceMimeType"
            );
        }
    }

    record CandidateResult(
        Path packageRoot,
        BimArtifactSemanticValidator.FragmentsProbe fragmentsProbe
    ) {

        public CandidateResult {
            packageRoot = Objects.requireNonNull(packageRoot, "packageRoot");
            fragmentsProbe = Objects.requireNonNull(
                fragmentsProbe,
                "fragmentsProbe"
            );
        }

        @Override
        public String toString() {
            return "CandidateResult[packageRoot=<redacted>, fragmentsProbe=<redacted>]";
        }
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
