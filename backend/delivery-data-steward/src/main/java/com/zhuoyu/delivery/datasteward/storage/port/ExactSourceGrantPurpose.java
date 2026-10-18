package com.zhuoyu.delivery.datasteward.storage.port;

public enum ExactSourceGrantPurpose {
    BIM_LW("bim-lw-v2-source-materialization"),
    BIM_LW_DISCOVERY("bim-lw-v2-auto-discovery"),
    FILE_DELIVERY("file-delivery-cache-upload");

    private final String audience;

    ExactSourceGrantPurpose(String audience) {
        this.audience = audience;
    }

    String audience() {
        return audience;
    }

    static ExactSourceGrantPurpose fromAudience(String audience) {
        for (ExactSourceGrantPurpose purpose : values()) {
            if (purpose.audience.equals(audience)) {
                return purpose;
            }
        }
        throw new IllegalArgumentException("unknown exact source audience");
    }
}
