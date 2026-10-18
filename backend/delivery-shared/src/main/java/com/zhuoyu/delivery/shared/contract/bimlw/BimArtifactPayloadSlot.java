package com.zhuoyu.delivery.shared.contract.bimlw;

import java.util.List;

public enum BimArtifactPayloadSlot {
    FRAGMENTS_MODEL("model.frag", "application/vnd.zhuoyu.bim.fragments"),
    PROPERTIES("properties.json", "application/json"),
    RELATIONS("relations.json", "application/json"),
    COMPONENT_INDEX("component-index.json", "application/json"),
    MODEL_METADATA("model-metadata.json", "application/json"),
    QUALITY_REPORT("quality-report.json", "application/json"),
    THUMBNAIL_IMAGE("thumbnail.png", "image/png"),
    PREVIEW_IMAGE("preview.png", "image/png");

    private static final List<BimArtifactPayloadSlot> REQUIRED_SLOTS =
        List.of(values());

    private final String defaultFileName;
    private final String defaultMimeType;

    BimArtifactPayloadSlot(String defaultFileName, String defaultMimeType) {
        this.defaultFileName = defaultFileName;
        this.defaultMimeType = defaultMimeType;
    }

    public String defaultFileName() {
        return defaultFileName;
    }

    public String defaultMimeType() {
        return defaultMimeType;
    }

    public static List<BimArtifactPayloadSlot> requiredSlots() {
        return REQUIRED_SLOTS;
    }
}
