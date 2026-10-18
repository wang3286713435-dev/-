package com.zhuoyu.delivery.visualization.bimlw.application.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ExactStagedV2PayloadReaderTest {

    @Test
    void mapsOneManifestPayloadToItsExactStagedReadCommand()
        throws Exception {
        ArtifactStorePort store = mock(ArtifactStorePort.class);
        ArtifactStorePort.V2PayloadStageResult stage = stage();
        BimOutputSlot slot = BimOutputSlot.PROPERTIES;
        ArtifactStorePort.V2StagedArtifact staged =
            stage.businessArtifacts().get(slot);
        BimArtifactManifestV2.Payload payload =
            new BimArtifactManifestV2.Payload(
                BimArtifactPayloadSlot.PROPERTIES,
                staged.handle().value(),
                staged.checksum(),
                staged.sizeBytes(),
                staged.mimeType(),
                true
            );
        byte[] body = "properties".getBytes(StandardCharsets.UTF_8);
        when(store.openStagedV2Payload(any())).thenReturn(
            new ArtifactStorePort.V2PayloadContent(
                new ByteArrayInputStream(body),
                staged.checksum(),
                staged.mimeType(),
                staged.sizeBytes()
            )
        );

        ExactStagedV2PayloadReader reader =
            new ExactStagedV2PayloadReader(store, stage);
        BimArtifactSemanticValidator.PayloadContent content =
            reader.open(payload);

        try (InputStream input = content.inputStream()) {
            assertThat(input.readAllBytes()).isEqualTo(body);
        }
        assertThat(content.mimeType()).isEqualTo(staged.mimeType());
        ArgumentCaptor<ArtifactStorePort.V2PayloadReadCommand> command =
            ArgumentCaptor.forClass(
                ArtifactStorePort.V2PayloadReadCommand.class
            );
        verify(store).openStagedV2Payload(command.capture());
        assertThat(command.getValue().batchHandle())
            .isEqualTo(stage.batchHandle());
        assertThat(command.getValue().attemptHandle())
            .isEqualTo(stage.attemptHandle());
        assertThat(command.getValue().idempotencyKey())
            .isEqualTo(stage.idempotencyKey());
        assertThat(command.getValue().slot()).isEqualTo(slot);
        assertThat(command.getValue().artifactHandle())
            .isEqualTo(staged.handle());
        assertThat(command.getValue().checksum())
            .isEqualTo(staged.checksum());
        assertThat(command.getValue().mimeType())
            .isEqualTo(staged.mimeType());
        assertThat(command.getValue().sizeBytes())
            .isEqualTo(staged.sizeBytes());
    }

    @Test
    void rejectsManifestEvidenceThatDoesNotMatchTheStagingResult() {
        ArtifactStorePort store = mock(ArtifactStorePort.class);
        ArtifactStorePort.V2PayloadStageResult stage = stage();
        ArtifactStorePort.V2StagedArtifact staged =
            stage.businessArtifacts().get(BimOutputSlot.PROPERTIES);
        BimArtifactManifestV2.Payload wrong =
            new BimArtifactManifestV2.Payload(
                BimArtifactPayloadSlot.PROPERTIES,
                "bimart_" + "f".repeat(64),
                staged.checksum(),
                staged.sizeBytes(),
                staged.mimeType(),
                true
            );

        assertThatThrownBy(() ->
            new ExactStagedV2PayloadReader(store, stage).open(wrong)
        ).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_PAYLOAD_BINDING_MISMATCH")
        );

        verify(store, never()).openStagedV2Payload(any());
    }

    @Test
    void closesAndRejectsReturnedMetadataThatDoesNotMatchTheCommand()
        throws Exception {
        ArtifactStorePort store = mock(ArtifactStorePort.class);
        ArtifactStorePort.V2PayloadStageResult stage = stage();
        ArtifactStorePort.V2StagedArtifact staged =
            stage.businessArtifacts().get(BimOutputSlot.PROPERTIES);
        BimArtifactManifestV2.Payload payload =
            new BimArtifactManifestV2.Payload(
                BimArtifactPayloadSlot.PROPERTIES,
                staged.handle().value(),
                staged.checksum(),
                staged.sizeBytes(),
                staged.mimeType(),
                true
            );
        AtomicBoolean closed = new AtomicBoolean();
        ByteArrayInputStream stream = new ByteArrayInputStream(new byte[] { 1 }) {
            @Override
            public void close() {
                closed.set(true);
            }
        };
        when(store.openStagedV2Payload(any())).thenReturn(
            new ArtifactStorePort.V2PayloadContent(
                stream,
                "f".repeat(64),
                staged.mimeType(),
                staged.sizeBytes()
            )
        );

        assertThatThrownBy(() ->
            new ExactStagedV2PayloadReader(store, stage).open(payload)
        ).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_PAYLOAD_BINDING_MISMATCH")
        );
        assertThat(closed).isTrue();
    }

    private static ArtifactStorePort.V2PayloadStageResult stage() {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        int index = 1;
        for (BimOutputSlot slot : ArtifactStorePort.v2BusinessSlots()) {
            BimArtifactPayloadSlot payloadSlot =
                BimArtifactPayloadSlot.valueOf(slot.name());
            artifacts.put(slot, new ArtifactStorePort.V2StagedArtifact(
                new ArtifactStorePort.V2ArtifactHandle(
                    "bimart_" + "%064x".formatted(index)
                ),
                "%064x".formatted(index + 100),
                payloadSlot.defaultMimeType(),
                index + 10L
            ));
            index++;
        }
        return new ArtifactStorePort.V2PayloadStageResult(
            new ArtifactStorePort.V2BatchHandle(
                "bimbatch_" + "1".repeat(64)
            ),
            new ArtifactStorePort.V2AttemptHandle(
                "bimattempt_" + "2".repeat(64)
            ),
            new ArtifactStorePort.V2IdempotencyKey(
                "bimcmd_" + "3".repeat(64)
            ),
            true,
            artifacts
        );
    }
}
