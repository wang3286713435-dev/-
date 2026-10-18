package com.zhuoyu.delivery.shared.contract.bimlw;

/**
 * Stable, non-disclosing error codes shared by the BIM lightweight services and
 * all three Viewer hosts.
 */
public enum BimLwErrorCode {
    ACCESS_CONTEXT_INVALID,
    PERMISSION_DENIED,
    PROJECT_NOT_FOUND,
    MODEL_NOT_FOUND,
    REVISION_NOT_FOUND,
    REVISION_MISMATCH,
    ARTIFACT_NOT_READY,
    ARTIFACT_NOT_FOUND,
    ARTIFACT_SET_CHANGED,
    ARTIFACT_DIGEST_MISMATCH,
    RANGE_INVALID,
    RANGE_NOT_SATISFIABLE,
    MULTI_RANGE_NOT_SUPPORTED,
    LAUNCH_CODE_INVALID,
    LAUNCH_CODE_EXPIRED,
    LAUNCH_CODE_REPLAYED,
    SESSION_INVALID,
    SESSION_EXPIRED,
    COMPONENT_CURSOR_INVALID,
    NOT_ADMITTED,
    OUTCOME_UNKNOWN,
    PROVIDER_UNAVAILABLE,
    UNSUPPORTED_SCHEMA;

    public static BimLwErrorCode fromWireValue(String wireValue) {
        if (wireValue == null) {
            throw unknown(null);
        }
        try {
            return valueOf(wireValue);
        } catch (IllegalArgumentException exception) {
            throw unknown(wireValue);
        }
    }

    private static IllegalArgumentException unknown(String wireValue) {
        return new IllegalArgumentException(
            "Unknown BIM-LW error code: " + String.valueOf(wireValue)
        );
    }
}
