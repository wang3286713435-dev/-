package com.zhuoyu.delivery.shared.contract.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BimLwEventContractTest {

    @Test
    void publicationStagesKeepVisualAndCollaborationReadinessSeparate() {
        assertThat(BimPublicationStage.values()).containsExactly(
            BimPublicationStage.VISUAL_READY,
            BimPublicationStage.COLLAB_READY
        );
        assertThat(BimPublicationStage.VISUAL_READY.wireValue())
            .isEqualTo("VISUAL_READY");
        assertThat(BimPublicationStage.COLLAB_READY.wireValue())
            .isEqualTo("COLLAB_READY");
    }

    @Test
    void publicationStageRejectsUnknownWireValues() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimPublicationStage.fromWireValue("READY"))
            .withMessageContaining("Unsupported BIM publication stage");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimPublicationStage.fromWireValue("visual_ready"))
            .withMessageContaining("Unsupported BIM publication stage");
    }

    @Test
    void eventTypesExposeOnlyTheThreeFrozenWireValues() {
        assertThat(BimLwEventType.values()).containsExactly(
            BimLwEventType.FILE_REVISION_OBJECT_READY,
            BimLwEventType.BIM_VISUAL_READY,
            BimLwEventType.BIM_COLLAB_READY
        );
        assertThat(BimLwEventType.BIM_VISUAL_READY.wireValue())
            .isEqualTo("BIM_VISUAL_READY");
    }

    @Test
    void eventTypeRejectsUnknownWireValues() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimLwEventType.fromWireValue("BIM_READY"))
            .withMessageContaining("Unsupported BIM-LW event type");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimLwEventType.fromWireValue("bim_visual_ready"))
            .withMessageContaining("Unsupported BIM-LW event type");
    }

    @Test
    void envelopeCarriesTheRequiredImmutableBusinessIdentity() {
        Instant occurredAt = Instant.parse("2026-07-26T00:00:00Z");

        BimLwEvents.Envelope envelope = new BimLwEvents.Envelope(
            "event-01",
            BimLwEvents.SCHEMA_VERSION,
            occurredAt,
            "project-503",
            "model-18497",
            "revision-7"
        );

        assertThat(envelope).satisfies(value -> {
            assertThat(value.eventId()).isEqualTo("event-01");
            assertThat(value.schemaVersion())
                .isEqualTo("bim-lw-event/1");
            assertThat(value.occurredAt()).isEqualTo(occurredAt);
            assertThat(value.projectId()).isEqualTo("project-503");
            assertThat(value.modelId()).isEqualTo("model-18497");
            assertThat(value.revisionId()).isEqualTo("revision-7");
        });
    }

    @Test
    void envelopeRejectsMissingRequiredIdentityFields() {
        assertEnvelopeRejected(" ", BimLwEvents.SCHEMA_VERSION, NOW,
            "project-503", "model-18497", "revision-7");
        assertEnvelopeRejected("event-01", " ", NOW,
            "project-503", "model-18497", "revision-7");
        assertEnvelopeRejected("event-01", BimLwEvents.SCHEMA_VERSION, null,
            "project-503", "model-18497", "revision-7");
        assertEnvelopeRejected("event-01", BimLwEvents.SCHEMA_VERSION, NOW,
            " ", "model-18497", "revision-7");
        assertEnvelopeRejected("event-01", BimLwEvents.SCHEMA_VERSION, NOW,
            "project-503", " ", "revision-7");
        assertEnvelopeRejected("event-01", BimLwEvents.SCHEMA_VERSION, NOW,
            "project-503", "model-18497", " ");
    }

    @Test
    void envelopeRejectsUnknownSchemaVersions() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwEvents.Envelope(
                "event-01",
                "bim-lw-event/99",
                NOW,
                "project-503",
                "model-18497",
                "revision-7"
            ))
            .withMessageContaining(BimLwEvents.SCHEMA_VERSION);
    }

    @Test
    void typedPayloadsMapToTheFrozenEventAndPublicationStages() {
        BimLwEvents.Event sourceReady = BimLwEvents.event(
            envelope(),
            new BimLwEvents.FileRevisionObjectReady(
                "asset-uuid-01",
                "file-78221",
                "source-version-42",
                "a".repeat(64),
                4096L,
                "IFC"
            )
        );
        BimLwEvents.Event visualReady = BimLwEvents.event(
            envelope(),
            new BimLwEvents.VisualReady(
                "artifact-set-01",
                "artifact-set-00",
                "b".repeat(64)
            )
        );
        BimLwEvents.Event collabReady = BimLwEvents.event(
            envelope(),
            new BimLwEvents.CollabReady(
                "artifact-set-01",
                "b".repeat(64),
                "mapping-02",
                "mapping-01",
                4200L
            )
        );

        assertThat(sourceReady.eventType())
            .isEqualTo(BimLwEventType.FILE_REVISION_OBJECT_READY);
        assertThat(sourceReady.publicationStage()).isEmpty();
        assertThat(visualReady.eventType())
            .isEqualTo(BimLwEventType.BIM_VISUAL_READY);
        assertThat(visualReady.publicationStage())
            .isEqualTo(Optional.of(BimPublicationStage.VISUAL_READY));
        assertThat(collabReady.eventType())
            .isEqualTo(BimLwEventType.BIM_COLLAB_READY);
        assertThat(collabReady.publicationStage())
            .isEqualTo(Optional.of(BimPublicationStage.COLLAB_READY));
    }

    @Test
    void collaborationReadyBindsTheExactVisualArtifactSet() {
        assertThat(Arrays.stream(
            BimLwEvents.CollabReady.class.getRecordComponents()
        ).map(component -> component.getName()))
            .containsExactly(
                "artifactSetId",
                "artifactSetDigest",
                "collabMappingVersion",
                "previousCollabMappingVersion",
                "componentCount"
            );
    }

    @Test
    void consumerIdempotencyKeyIsTheConsumerAndEventPair() {
        BimLwEvents.ConsumerIdempotencyKey first =
            envelope().consumerIdempotencyKey("bim-lw-planner");
        BimLwEvents.ConsumerIdempotencyKey duplicate =
            envelope().consumerIdempotencyKey("bim-lw-planner");
        BimLwEvents.ConsumerIdempotencyKey anotherConsumer =
            envelope().consumerIdempotencyKey("bim-lw-projection");

        assertThat(first.consumerName()).isEqualTo("bim-lw-planner");
        assertThat(first.eventId()).isEqualTo("event-01");
        assertThat(duplicate).isEqualTo(first);
        assertThat(anotherConsumer).isNotEqualTo(first);
    }

    @Test
    void payloadsRejectIncompleteOrNonCanonicalPublicationIdentity() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwEvents.FileRevisionObjectReady(
                "asset-uuid-01",
                "file-78221",
                "source-version-42",
                "not-a-sha256",
                4096L,
                "IFC"
            ))
            .withMessageContaining("sourceChecksum");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwEvents.FileRevisionObjectReady(
                "asset-uuid-01",
                "file-78221",
                "source-version-42",
                "a".repeat(64),
                0L,
                "IFC"
            ))
            .withMessageContaining("sourceSizeBytes");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwEvents.FileRevisionObjectReady(
                "asset-uuid-01",
                "file-78221",
                "source-version-42",
                "a".repeat(64),
                4096L,
                "DWG"
            ))
            .withMessageContaining("format");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwEvents.VisualReady(
                "artifact-set-01",
                null,
                "not-a-sha256"
            ))
            .withMessageContaining("artifactSetDigest");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwEvents.CollabReady(
                "artifact-set-01",
                "b".repeat(64),
                "mapping-02",
                null,
                -1L
            ))
            .withMessageContaining("componentCount");
    }

    @Test
    void eventContractsNeverExposeStorageLocationFields() {
        List<String> componentNames = List.of(
            BimLwEvents.Envelope.class,
            BimLwEvents.FileRevisionObjectReady.class,
            BimLwEvents.VisualReady.class,
            BimLwEvents.CollabReady.class
        ).stream()
            .flatMap(type -> Arrays.stream(type.getRecordComponents()))
            .map(component -> component.getName().toLowerCase())
            .toList();

        assertThat(componentNames).noneMatch(name ->
            name.contains("bucket")
                || name.contains("objectkey")
                || name.contains("objectpath")
                || name.contains("naspath")
                || name.contains("miniopath")
        );
    }

    @Test
    void allThreeEventsRoundTripWithEventTypeAsTheWireDiscriminator()
        throws Exception {
        ObjectMapper mapper = eventMapper();
        List<BimLwEvents.Event> events = List.of(
            BimLwEvents.event(
                envelope(),
                new BimLwEvents.FileRevisionObjectReady(
                    "asset-uuid-01",
                    "file-78221",
                    "source-version-42",
                    "a".repeat(64),
                    4096L,
                    "IFC"
                )
            ),
            BimLwEvents.event(
                envelope(),
                new BimLwEvents.VisualReady(
                    "artifact-set-01",
                    null,
                    "b".repeat(64)
                )
            ),
            BimLwEvents.event(
                envelope(),
                new BimLwEvents.CollabReady(
                    "artifact-set-01",
                    "b".repeat(64),
                    "mapping-02",
                    null,
                    4200L
                )
            )
        );

        for (BimLwEvents.Event event : events) {
            String json = mapper.writeValueAsString(event);
            assertThat(mapper.readValue(json, BimLwEvents.Event.class))
                .isEqualTo(event);
        }
    }

    private static final Instant NOW = Instant.parse("2026-07-26T00:00:00Z");

    private static ObjectMapper eventMapper() {
        SimpleModule timeModule = new SimpleModule();
        timeModule.addSerializer(Instant.class, new JsonSerializer<>() {
            @Override
            public void serialize(
                Instant value,
                JsonGenerator generator,
                SerializerProvider serializers
            ) throws IOException {
                generator.writeString(value.toString());
            }
        });
        timeModule.addDeserializer(Instant.class, new JsonDeserializer<>() {
            @Override
            public Instant deserialize(
                JsonParser parser,
                DeserializationContext context
            ) throws IOException {
                return Instant.parse(parser.getValueAsString());
            }
        });
        return new ObjectMapper().registerModule(timeModule);
    }

    private static BimLwEvents.Envelope envelope() {
        return new BimLwEvents.Envelope(
            "event-01",
            BimLwEvents.SCHEMA_VERSION,
            NOW,
            "project-503",
            "model-18497",
            "revision-7"
        );
    }

    private static void assertEnvelopeRejected(
        String eventId,
        String schemaVersion,
        Instant occurredAt,
        String projectId,
        String modelId,
        String revisionId
    ) {
        assertThatIllegalArgumentException().isThrownBy(() ->
            new BimLwEvents.Envelope(
                eventId,
                schemaVersion,
                occurredAt,
                projectId,
                modelId,
                revisionId
            )
        );
    }
}
