package com.zhuoyu.delivery.shared.contract.bimlw;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum BimPublicationStage {
    VISUAL_READY,
    COLLAB_READY;

    @JsonValue
    public String wireValue() {
        return name();
    }

    @JsonCreator
    public static BimPublicationStage fromWireValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                "BIM publication stage must not be blank"
            );
        }
        try {
            return valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                "Unsupported BIM publication stage: " + value,
                exception
            );
        }
    }
}
