package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable component projection input produced by the semantic validation pass.
 * It deliberately contains no platform-assigned component identity or code.
 */
public record ComponentProjectionSeed(
    String artifactSetDigest,
    PayloadDigests payloadDigests,
    List<Component> components
) {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public ComponentProjectionSeed {
        artifactSetDigest = requireDigest(
            artifactSetDigest,
            "artifactSetDigest"
        );
        payloadDigests = Objects.requireNonNull(
            payloadDigests,
            "payloadDigests"
        );
        components = List.copyOf(
            Objects.requireNonNull(components, "components")
        );
        if (components.isEmpty()) {
            throw new IllegalArgumentException("components must not be empty");
        }
        Set<String> stableIds = new HashSet<>();
        long previousLocalId = 0L;
        for (Component component : components) {
            if (component.localId() == previousLocalId) {
                throw new IllegalArgumentException("localId must be unique");
            }
            if (component.localId() < previousLocalId) {
                throw new IllegalArgumentException(
                    "components must be sorted by localId"
                );
            }
            if (!stableIds.add(component.sourceStableId())) {
                throw new IllegalArgumentException(
                    "sourceStableId must be unique"
                );
            }
            previousLocalId = component.localId();
        }
    }

    public record PayloadDigests(
        String componentIndex,
        String properties,
        String relations
    ) {
        public PayloadDigests {
            componentIndex = requireDigest(componentIndex, "componentIndex");
            properties = requireDigest(properties, "properties");
            relations = requireDigest(relations, "relations");
        }
    }

    public record Component(
        long localId,
        String sourceStableId,
        String name,
        String category,
        String type,
        String floor,
        Long parentLocalId
    ) {
        public Component(
            long localId,
            String sourceStableId,
            String name,
            String category,
            String type,
            String floor
        ) {
            this(localId, sourceStableId, name, category, type, floor, null);
        }

        public Component {
            if (localId <= 0L) {
                throw new IllegalArgumentException("localId must be positive");
            }
            sourceStableId = requireText(sourceStableId, "sourceStableId");
            name = requireText(name, "name");
            category = requireText(category, "category");
            type = optionalText(type);
            floor = optionalText(floor);
            if (parentLocalId != null
                && (parentLocalId <= 0L || parentLocalId == localId)) {
                throw new IllegalArgumentException(
                    "parentLocalId must reference a different positive component"
                );
            }
        }
    }

    private static String requireDigest(String value, String fieldName) {
        if (value == null || !SHA256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                fieldName + " must be a lowercase SHA-256 digest"
            );
        }
        return value;
    }

    private static String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private static String optionalText(String value) {
        return value == null ? null : requireText(value, "optional value");
    }
}
