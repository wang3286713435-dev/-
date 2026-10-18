package com.zhuoyu.delivery.shared.contract.bimlw;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class BimLwEvents {

    public static final String SCHEMA_VERSION = "bim-lw-event/1";
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> SUPPORTED_SOURCE_FORMATS = Set.of(
        "IFC",
        "RVT"
    );

    private BimLwEvents() {
    }

    public static Event event(Envelope envelope, Payload payload) {
        Objects.requireNonNull(payload, "payload");
        return new Event(envelope, payload.eventType(), payload);
    }

    public record Event(
        Envelope envelope,
        BimLwEventType eventType,
        Payload payload
    ) {
        public Event {
            envelope = Objects.requireNonNull(envelope, "envelope");
            eventType = Objects.requireNonNull(eventType, "eventType");
            payload = Objects.requireNonNull(payload, "payload");
            if (eventType != payload.eventType()) {
                throw new IllegalArgumentException(
                    "eventType does not match payload"
                );
            }
        }

        public Optional<BimPublicationStage> publicationStage() {
            return payload.publicationStage();
        }
    }

    @JsonTypeInfo(
        use = JsonTypeInfo.Id.NAME,
        include = JsonTypeInfo.As.EXTERNAL_PROPERTY,
        property = "eventType"
    )
    @JsonSubTypes({
        @JsonSubTypes.Type(
            value = FileRevisionObjectReady.class,
            name = "FILE_REVISION_OBJECT_READY"
        ),
        @JsonSubTypes.Type(
            value = VisualReady.class,
            name = "BIM_VISUAL_READY"
        ),
        @JsonSubTypes.Type(
            value = CollabReady.class,
            name = "BIM_COLLAB_READY"
        )
    })
    public sealed interface Payload permits
        FileRevisionObjectReady,
        VisualReady,
        CollabReady {

        BimLwEventType eventType();

        default Optional<BimPublicationStage> publicationStage() {
            return Optional.empty();
        }
    }

    public record FileRevisionObjectReady(
        String canonicalAssetUuid,
        String fileId,
        String sourceObjectVersionId,
        String sourceChecksum,
        long sourceSizeBytes,
        String format
    ) implements Payload {
        public FileRevisionObjectReady {
            canonicalAssetUuid = requireText(
                canonicalAssetUuid,
                "canonicalAssetUuid"
            );
            fileId = requireText(fileId, "fileId");
            sourceObjectVersionId = requireText(
                sourceObjectVersionId,
                "sourceObjectVersionId"
            );
            sourceChecksum = requireSha256(
                sourceChecksum,
                "sourceChecksum"
            );
            if (sourceSizeBytes <= 0L) {
                throw new IllegalArgumentException(
                    "sourceSizeBytes must be positive"
                );
            }
            format = requireText(format, "format").toUpperCase(Locale.ROOT);
            if (!SUPPORTED_SOURCE_FORMATS.contains(format)) {
                throw new IllegalArgumentException(
                    "format must be IFC or RVT"
                );
            }
        }

        @Override
        public BimLwEventType eventType() {
            return BimLwEventType.FILE_REVISION_OBJECT_READY;
        }
    }

    public record VisualReady(
        String artifactSetId,
        String previousVisualReadyArtifactSetId,
        String artifactSetDigest
    ) implements Payload {
        public VisualReady {
            artifactSetId = requireText(artifactSetId, "artifactSetId");
            previousVisualReadyArtifactSetId = requireOptionalText(
                previousVisualReadyArtifactSetId,
                "previousVisualReadyArtifactSetId"
            );
            artifactSetDigest = requireSha256(
                artifactSetDigest,
                "artifactSetDigest"
            );
        }

        @Override
        public BimLwEventType eventType() {
            return BimLwEventType.BIM_VISUAL_READY;
        }

        @Override
        public Optional<BimPublicationStage> publicationStage() {
            return Optional.of(BimPublicationStage.VISUAL_READY);
        }
    }

    public record CollabReady(
        String artifactSetId,
        String artifactSetDigest,
        String collabMappingVersion,
        String previousCollabMappingVersion,
        long componentCount
    ) implements Payload {
        public CollabReady {
            artifactSetId = requireText(artifactSetId, "artifactSetId");
            artifactSetDigest = requireSha256(
                artifactSetDigest,
                "artifactSetDigest"
            );
            collabMappingVersion = requireText(
                collabMappingVersion,
                "collabMappingVersion"
            );
            previousCollabMappingVersion = requireOptionalText(
                previousCollabMappingVersion,
                "previousCollabMappingVersion"
            );
            if (componentCount < 0L) {
                throw new IllegalArgumentException(
                    "componentCount must not be negative"
                );
            }
        }

        @Override
        public BimLwEventType eventType() {
            return BimLwEventType.BIM_COLLAB_READY;
        }

        @Override
        public Optional<BimPublicationStage> publicationStage() {
            return Optional.of(BimPublicationStage.COLLAB_READY);
        }
    }

    public record ConsumerIdempotencyKey(
        String consumerName,
        String eventId
    ) {
        public ConsumerIdempotencyKey {
            consumerName = requireText(consumerName, "consumerName");
            eventId = requireText(eventId, "eventId");
        }
    }

    public record Envelope(
        String eventId,
        String schemaVersion,
        Instant occurredAt,
        String projectId,
        String modelId,
        String revisionId
    ) {
        public Envelope {
            eventId = requireText(eventId, "eventId");
            schemaVersion = requireText(schemaVersion, "schemaVersion");
            if (!SCHEMA_VERSION.equals(schemaVersion)) {
                throw new IllegalArgumentException(
                    "schemaVersion must be " + SCHEMA_VERSION
                );
            }
            if (occurredAt == null) {
                throw new IllegalArgumentException(
                    "occurredAt must not be null"
                );
            }
            projectId = requireText(projectId, "projectId");
            modelId = requireText(modelId, "modelId");
            revisionId = requireText(revisionId, "revisionId");
        }

        public ConsumerIdempotencyKey consumerIdempotencyKey(
            String consumerName
        ) {
            return new ConsumerIdempotencyKey(consumerName, eventId);
        }
    }

    private static String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                fieldName + " must not be blank"
            );
        }
        return value.trim();
    }

    private static String requireOptionalText(
        String value,
        String fieldName
    ) {
        return value == null ? null : requireText(value, fieldName);
    }

    private static String requireSha256(String value, String fieldName) {
        value = requireText(value, fieldName);
        if (!SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                fieldName + " must be lowercase SHA-256"
            );
        }
        return value;
    }
}
