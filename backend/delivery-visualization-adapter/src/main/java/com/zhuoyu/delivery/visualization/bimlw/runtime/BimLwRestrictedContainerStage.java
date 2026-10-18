package com.zhuoyu.delivery.visualization.bimlw.runtime;

/** Fixed conversion stages; this enum is not an arbitrary command selector. */
public enum BimLwRestrictedContainerStage {
    IFC_EVIDENCE("BIM_LW_IFC_EVIDENCE"),
    FRAGMENTS_CANDIDATE("BIM_LW_FRAGMENTS_CONVERSION"),
    FRAGMENTS_PROBE("BIM_LW_FRAGMENTS_PROBE");

    private final String errorPrefix;

    BimLwRestrictedContainerStage(String errorPrefix) {
        this.errorPrefix = errorPrefix;
    }

    public String errorCode(String suffix) {
        return errorPrefix + "_" + suffix;
    }
}
