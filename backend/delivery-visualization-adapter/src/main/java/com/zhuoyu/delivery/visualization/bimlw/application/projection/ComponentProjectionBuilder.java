package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Joins optional DataHub-owned locators without allocating any identity. */
public final class ComponentProjectionBuilder {

    public ComponentProjectionSnapshot build(
        ComponentProjectionSeed seed,
        String projectionVersion,
        Map<Long, String> platformLocators
    ) {
        Objects.requireNonNull(seed, "seed");
        Map<Long, String> locatorSnapshot = Map.copyOf(
            Objects.requireNonNull(platformLocators, "platformLocators")
        );
        Set<Long> validatedIds = new HashSet<>();
        seed.components().forEach(component ->
            validatedIds.add(component.localId())
        );
        if (!validatedIds.containsAll(locatorSnapshot.keySet())) {
            throw new IllegalArgumentException(
                "platform locator must reference a validated component"
            );
        }
        Set<String> uniqueLocators = new HashSet<>();
        for (String locator : locatorSnapshot.values()) {
            if (locator == null || locator.isBlank()) {
                throw new IllegalArgumentException(
                    "platform locator must not be blank"
                );
            }
            if (!uniqueLocators.add(locator.trim())) {
                throw new IllegalArgumentException(
                    "platform locator must be unique"
                );
            }
        }
        List<ComponentProjectionSnapshot.Component> components =
            seed.components().stream()
                .map(component -> new ComponentProjectionSnapshot.Component(
                    component.localId(),
                    component.sourceStableId(),
                    component.name(),
                    component.category(),
                    component.type(),
                    component.floor(),
                    locatorSnapshot.get(component.localId())
                ))
                .toList();
        return new ComponentProjectionSnapshot(
            seed.artifactSetDigest(),
            projectionVersion,
            seed.payloadDigests(),
            components
        );
    }
}
