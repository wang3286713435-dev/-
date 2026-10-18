package com.zhuoyu.delivery.visualization.bimlw.domain;

import java.util.Objects;

public record StableComponentSourceKey(
    long modelId,
    ComponentSourceSystem sourceSystem,
    String sourceStableId
) {

    public StableComponentSourceKey {
        if (modelId <= 0) {
            throw new IllegalArgumentException("modelId must be positive");
        }
        sourceSystem = Objects.requireNonNull(sourceSystem, "sourceSystem");
        if (sourceStableId == null || sourceStableId.isBlank()) {
            throw new IllegalArgumentException("sourceStableId must not be blank");
        }
        sourceStableId = sourceStableId.trim();
        if (sourceStableId.length() > 512) {
            throw new IllegalArgumentException("sourceStableId exceeds 512 characters");
        }
        if (sourceStableId.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("sourceStableId contains control characters");
        }
    }
}
