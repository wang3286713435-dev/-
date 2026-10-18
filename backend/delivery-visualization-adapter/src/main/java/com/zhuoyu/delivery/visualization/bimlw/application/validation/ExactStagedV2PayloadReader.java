package com.zhuoyu.delivery.visualization.bimlw.application.validation;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.io.IOException;
import java.util.Objects;

/**
 * Validator-facing reader bound to one authoritative V2 staging result.
 *
 * <p>Every manifest payload must match the original staging evidence before
 * an object stream can be opened. Physical storage coordinates never enter
 * this application layer.</p>
 */
public final class ExactStagedV2PayloadReader
    implements BimArtifactSemanticValidator.PayloadReader {

    private final ArtifactStorePort artifactStore;
    private final ArtifactStorePort.V2PayloadStageResult payloadStage;

    public ExactStagedV2PayloadReader(
        ArtifactStorePort artifactStore,
        ArtifactStorePort.V2PayloadStageResult payloadStage
    ) {
        this.artifactStore = Objects.requireNonNull(
            artifactStore,
            "artifactStore"
        );
        this.payloadStage = Objects.requireNonNull(
            payloadStage,
            "payloadStage"
        );
    }

    @Override
    public BimArtifactSemanticValidator.PayloadContent open(
        BimArtifactManifestV2.Payload payload
    ) {
        Objects.requireNonNull(payload, "payload");
        BimOutputSlot slot;
        try {
            slot = BimOutputSlot.valueOf(payload.slot().name());
        } catch (RuntimeException ignored) {
            throw bindingMismatch();
        }
        ArtifactStorePort.V2StagedArtifact staged =
            payloadStage.businessArtifacts().get(slot);
        if (
            staged == null
                || !staged.handle().value().equals(payload.artifactRef())
                || !staged.checksum().equals(payload.checksum())
                || !staged.mimeType().equals(payload.mimeType())
                || staged.sizeBytes() != payload.sizeBytes()
        ) {
            throw bindingMismatch();
        }

        ArtifactStorePort.V2PayloadContent content =
            artifactStore.openStagedV2Payload(
                new ArtifactStorePort.V2PayloadReadCommand(
                    payloadStage.batchHandle(),
                    payloadStage.attemptHandle(),
                    payloadStage.idempotencyKey(),
                    slot,
                    staged.handle(),
                    staged.checksum(),
                    staged.mimeType(),
                    staged.sizeBytes()
                )
            );
        if (
            !staged.checksum().equals(content.checksum())
                || !staged.mimeType().equals(content.mimeType())
                || staged.sizeBytes() != content.sizeBytes()
        ) {
            closeQuietly(content);
            throw bindingMismatch();
        }
        return new BimArtifactSemanticValidator.PayloadContent(
            content.inputStream(),
            content.mimeType()
        );
    }

    private static void closeQuietly(
        ArtifactStorePort.V2PayloadContent content
    ) {
        try {
            content.inputStream().close();
        } catch (IOException ignored) {
            // Binding mismatch is authoritative and deliberately sanitized.
        }
    }

    private static BimArtifactValidationException bindingMismatch() {
        return new BimArtifactValidationException(
            "BIM_LW_PAYLOAD_BINDING_MISMATCH"
        );
    }
}
