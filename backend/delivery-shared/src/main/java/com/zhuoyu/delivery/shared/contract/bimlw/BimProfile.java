package com.zhuoyu.delivery.shared.contract.bimlw;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum BimProfile {
    THUMBNAIL,
    QUICK_3D,
    BIM_VIEW,
    LEGACY_BIM;

    @JsonValue
    public String wireValue() {
        return name();
    }

    @JsonCreator
    public static BimProfile fromWireValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("BIM profile must not be blank");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if ("IFC_BIM".equals(normalized)) {
            return BIM_VIEW;
        }
        try {
            return valueOf(normalized);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Unsupported BIM profile: " + value, exception);
        }
    }
}
