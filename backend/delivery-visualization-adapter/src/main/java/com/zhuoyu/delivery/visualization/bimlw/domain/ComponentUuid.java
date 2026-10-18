package com.zhuoyu.delivery.visualization.bimlw.domain;

import java.util.Objects;
import java.util.UUID;

public record ComponentUuid(UUID value) {

    public ComponentUuid {
        value = Objects.requireNonNull(value, "value");
    }

    public static ComponentUuid fromString(String value) {
        return new ComponentUuid(UUID.fromString(value));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
