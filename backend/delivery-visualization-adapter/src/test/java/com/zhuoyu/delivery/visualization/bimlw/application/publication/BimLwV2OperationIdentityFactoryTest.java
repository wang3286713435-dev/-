package com.zhuoyu.delivery.visualization.bimlw.application.publication;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.util.List;
import org.junit.jupiter.api.Test;

class BimLwV2OperationIdentityFactoryTest {

    private static final String SOURCE_CHECKSUM = "a".repeat(64);
    private static final String CONFIG_DIGEST = "b".repeat(64);
    private static final String WORKER_BUILD = "sha256:" + "c".repeat(64);
    private static final String ASSET_UUID =
        "75fc1d47-da52-4737-9491-b8a825a4e2d0";

    @Test
    void derivesTheSameOpaqueIdentityAcrossProcessReplay() {
        BimLwV2AttemptContext context = context();
        BimLwV2AttemptTargetMapper.MappedTargets targets =
            new BimLwV2AttemptTargetMapper().map(context);
        VerifiedBimArtifactPackage candidate = candidate("d".repeat(64));

        BimLwV2OperationIdentityFactory.OperationIdentity first =
            new BimLwV2OperationIdentityFactory().derive(
                context,
                targets,
                candidate
            );
        BimLwV2OperationIdentityFactory.OperationIdentity replay =
            new BimLwV2OperationIdentityFactory().derive(
                context,
                targets,
                candidate
            );

        assertThat(replay).isEqualTo(first);
        assertThat(first.batchHandle().value())
            .matches("bimbatch_[0-9a-f]{64}");
        assertThat(first.attemptHandle().value())
            .matches("bimattempt_[0-9a-f]{64}");
        assertThat(first.idempotencyKey().value())
            .matches("bimcmd_[0-9a-f]{64}");
        assertThat(first.readyEventId().toString())
            .matches("[0-9a-f]{8}-[0-9a-f]{4}-8[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
        assertThat(new BimLwV2OperationIdentityFactory().deriveReadyEventId(
            first.batchHandle(),
            first.attemptHandle(),
            first.idempotencyKey()
        )).isEqualTo(first.readyEventId());
    }

    @Test
    void keepsAttemptIdentityButChangesBatchPublicationIdentityForNewEvidence() {
        BimLwV2AttemptContext context = context();
        BimLwV2AttemptTargetMapper.MappedTargets targets =
            new BimLwV2AttemptTargetMapper().map(context);
        BimLwV2OperationIdentityFactory factory =
            new BimLwV2OperationIdentityFactory();

        BimLwV2OperationIdentityFactory.OperationIdentity first =
            factory.derive(context, targets, candidate("d".repeat(64)));
        BimLwV2OperationIdentityFactory.OperationIdentity changed =
            factory.derive(context, targets, candidate("e".repeat(64)));

        assertThat(changed.attemptHandle()).isEqualTo(first.attemptHandle());
        assertThat(changed.batchHandle()).isNotEqualTo(first.batchHandle());
        assertThat(changed.idempotencyKey()).isNotEqualTo(first.idempotencyKey());
        assertThat(changed.readyEventId()).isNotEqualTo(first.readyEventId());
    }

    @Test
    void neverRebindsOneBatchHandleToAnotherCanonicalAttempt() {
        BimLwV2OperationIdentityFactory factory =
            new BimLwV2OperationIdentityFactory();
        BimLwV2AttemptContext firstContext = context(701L, 2);
        BimLwV2AttemptContext retryContext = context(702L, 3);
        VerifiedBimArtifactPackage candidate = candidate("d".repeat(64));

        BimLwV2OperationIdentityFactory.OperationIdentity first =
            factory.derive(
                firstContext,
                new BimLwV2AttemptTargetMapper().map(firstContext),
                candidate
            );
        BimLwV2OperationIdentityFactory.OperationIdentity retry =
            factory.derive(
                retryContext,
                new BimLwV2AttemptTargetMapper().map(retryContext),
                candidate
            );

        assertThat(retry.attemptHandle()).isNotEqualTo(first.attemptHandle());
        assertThat(retry.batchHandle()).isNotEqualTo(first.batchHandle());
        assertThat(retry.idempotencyKey()).isNotEqualTo(first.idempotencyKey());
        assertThat(retry.readyEventId()).isNotEqualTo(first.readyEventId());
    }

    @Test
    void changesEveryOperationIdentityWhenOnlyThePhysicalSourceBindingChanges() {
        BimLwV2OperationIdentityFactory factory =
            new BimLwV2OperationIdentityFactory();
        BimLwV2AttemptContext firstContext = context(
            701L, 2, 4026L, "physical-v1"
        );
        BimLwV2AttemptContext driftedContext = context(
            701L, 2, 4027L, "physical-v2"
        );
        VerifiedBimArtifactPackage candidate = candidate("d".repeat(64));

        BimLwV2OperationIdentityFactory.OperationIdentity first = factory.derive(
            firstContext,
            new BimLwV2AttemptTargetMapper().map(firstContext),
            candidate
        );
        BimLwV2OperationIdentityFactory.OperationIdentity drifted = factory.derive(
            driftedContext,
            new BimLwV2AttemptTargetMapper().map(driftedContext),
            candidate
        );

        assertThat(drifted.attemptHandle()).isNotEqualTo(first.attemptHandle());
        assertThat(drifted.batchHandle()).isNotEqualTo(first.batchHandle());
        assertThat(drifted.idempotencyKey()).isNotEqualTo(first.idempotencyKey());
        assertThat(drifted.readyEventId()).isNotEqualTo(first.readyEventId());
    }

    private static BimLwV2AttemptContext context() {
        return context(701L, 2);
    }

    private static BimLwV2AttemptContext context(
        long attemptId,
        int attemptNo
    ) {
        return context(attemptId, attemptNo, 4026L, "physical-v1");
    }

    private static BimLwV2AttemptContext context(
        long attemptId,
        int attemptNo,
        long storageObjectId,
        String physicalObjectVersionId
    ) {
        return new BimLwV2AttemptContext(
            attemptId,
            501L,
            attemptNo,
            3L,
            "f".repeat(64),
            503L,
            601L,
            3813L,
            ASSET_UUID,
            9001L,
            9101L,
            3026L,
            storageObjectId,
            physicalObjectVersionId,
            SOURCE_CHECKSUM,
            1024L,
            "application/x-step",
            "BIM_VIEW",
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            "IFC_OPEN_SOURCE",
            new BimLwV2DesiredTarget(
                WORKER_BUILD,
                "web-ifc-0.0.75",
                CONFIG_DIGEST
            )
        );
    }

    private static VerifiedBimArtifactPackage candidate(
        String manifestChecksum
    ) {
        List<VerifiedBimArtifactPackage.VerifiedArtifact> artifacts =
            ArtifactStorePort.v2BusinessSlots().stream()
                .map(slot -> new VerifiedBimArtifactPackage.VerifiedArtifact(
                    slot,
                    slot.name().toLowerCase() + ".bin",
                    mimeType(slot),
                    checksum(slot),
                    100L + slot.ordinal()
                ))
                .toList();
        return new VerifiedBimArtifactPackage(
            "bim-lw-artifact-set/1",
            BimProfile.BIM_VIEW,
            "CANDIDATE_UNBOUND",
            new VerifiedBimArtifactPackage.VerifiedManifest(
                manifestChecksum,
                512L
            ),
            new VerifiedBimArtifactPackage.VerifiedSource(
                "IFC",
                "IFC4",
                SOURCE_CHECKSUM,
                1024L
            ),
            new VerifiedBimArtifactPackage.VerifiedConverter(
                "IFC_OPEN_SOURCE",
                "web-ifc-0.0.75",
                "0.0.75",
                WORKER_BUILD
            ),
            new VerifiedBimArtifactPackage.VerifiedConfig(CONFIG_DIGEST),
            new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
                true,
                2L,
                2L,
                2L,
                0L,
                "NONE",
                "IFC_GLOBAL_ID"
            ),
            artifacts
        );
    }

    private static String checksum(BimOutputSlot slot) {
        return Integer.toHexString(slot.ordinal() + 1).repeat(64);
    }

    private static String mimeType(BimOutputSlot slot) {
        return switch (slot) {
            case THUMBNAIL_IMAGE, PREVIEW_IMAGE -> "image/png";
            case FRAGMENTS_MODEL -> "application/octet-stream";
            case PROPERTIES, RELATIONS, COMPONENT_INDEX, MODEL_METADATA,
                 QUALITY_REPORT -> "application/json";
            default -> throw new IllegalArgumentException();
        };
    }
}
