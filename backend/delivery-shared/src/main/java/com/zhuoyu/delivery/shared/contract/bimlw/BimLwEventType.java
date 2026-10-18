package com.zhuoyu.delivery.shared.contract.bimlw;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum BimLwEventType {
    FILE_REVISION_OBJECT_READY,
    BIM_VISUAL_READY,
    BIM_COLLAB_READY;

    @JsonValue
    public String wireValue() {
        return name();
    }

    @JsonCreator
    public static BimLwEventType fromWireValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                "BIM-LW event type must not be blank"
            );
        }
        try {
            return valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                "Unsupported BIM-LW event type: " + value,
                exception
            );
        }
    }
}
