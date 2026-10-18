package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Immutable, query-ready view of one exact validated artifact set. */
public record ComponentProjectionSnapshot(
    String artifactSetDigest,
    String projectionVersion,
    ComponentProjectionSeed.PayloadDigests payloadDigests,
    List<Component> components
) {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    public ComponentProjectionSnapshot {
        if (
            artifactSetDigest == null
                || !SHA256.matcher(artifactSetDigest).matches()
        ) {
            throw new IllegalArgumentException(
                "artifactSetDigest must be a lowercase SHA-256 digest"
            );
        }
        projectionVersion = requireText(
            projectionVersion,
            "projectionVersion"
        );
        payloadDigests = Objects.requireNonNull(
            payloadDigests,
            "payloadDigests"
        );
        components = List.copyOf(
            Objects.requireNonNull(components, "components").stream()
                .sorted(Comparator.comparingLong(Component::localId))
                .toList()
        );
        if (components.isEmpty()) {
            throw new IllegalArgumentException("components must not be empty");
        }
        Set<Long> localIds = new HashSet<>();
        Set<String> stableIds = new HashSet<>();
        Set<String> platformLocators = new HashSet<>();
        for (Component component : components) {
            if (!localIds.add(component.localId())) {
                throw new IllegalArgumentException("localId must be unique");
            }
            if (!stableIds.add(component.sourceStableId())) {
                throw new IllegalArgumentException(
                    "sourceStableId must be unique"
                );
            }
            if (
                component.platformLocator() != null
                    && !platformLocators.add(component.platformLocator())
            ) {
                throw new IllegalArgumentException(
                    "platformLocator must be unique"
                );
            }
        }
    }

    public record Component(
        long localId,
        String sourceStableId,
        String name,
        String category,
        String type,
        String floor,
        String platformLocator
    ) {
        public Component {
            if (localId <= 0L) {
                throw new IllegalArgumentException("localId must be positive");
            }
            sourceStableId = requireText(sourceStableId, "sourceStableId");
            name = requireText(name, "name");
            category = requireText(category, "category");
            type = optionalText(type);
            floor = optionalText(floor);
            platformLocator = optionalText(platformLocator);
        }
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
