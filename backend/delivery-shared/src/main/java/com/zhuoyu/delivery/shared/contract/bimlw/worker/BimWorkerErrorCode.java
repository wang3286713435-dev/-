package com.zhuoyu.delivery.shared.contract.bimlw.worker;

/** Stable, non-disclosing protocol errors shared by DataHub and BIM nodes. */
public enum BimWorkerErrorCode {
    PROTOCOL_VERSION_UNSUPPORTED,
    PROTOCOL_MESSAGE_INVALID,
    REQUEST_REPLAYED,
    NODE_NOT_REGISTERED,
    NODE_IDENTITY_MISMATCH,
    NODE_CERTIFICATE_EXPIRED,
    NODE_CERTIFICATE_REVOKED,
    NODE_DRAINING,
    NODE_CAPABILITY_MISMATCH,
    NODE_RESOURCE_LIMIT,
    AGENT_UPGRADE_REQUIRED,
    CLOCK_SKEW_TOO_LARGE,
    ATTEMPT_NOT_AVAILABLE,
    ATTEMPT_NOT_RUNNING,
    ATTEMPT_BINDING_MISMATCH,
    ATTEMPT_CREDENTIAL_INVALID,
    ATTEMPT_CANCELED,
    LEASE_EXPIRED,
    LEASE_EPOCH_MISMATCH,
    FENCING_TOKEN_MISMATCH,
    SOURCE_BINDING_CHANGED,
    EXPORT_TICKET_INVALID,
    EXPORT_TICKET_EXPIRED,
    EXPORT_TICKET_REPLAYED,
    TRANSFER_SESSION_INVALID,
    TRANSFER_SESSION_EXPIRED,
    TRANSFER_SESSION_INSTANCE_MISMATCH,
    TRANSFER_RANGE_OUT_OF_ORDER,
    TRANSFER_RANGE_TOO_LARGE,
    TRANSFER_RANGE_NOT_SATISFIABLE,
    TRANSFER_BACKPRESSURE,
    UPLOAD_SESSION_INVALID,
    UPLOAD_SESSION_EXPIRED,
    UPLOAD_SESSION_REPLAYED,
    UPLOAD_PART_OUT_OF_ORDER,
    UPLOAD_PART_TOO_LARGE,
    UPLOAD_PART_MISMATCH,
    UPLOAD_INCOMPLETE,
    UPLOAD_BACKPRESSURE,
    ARTIFACT_SET_INVALID,
    ARTIFACT_SET_DIGEST_MISMATCH,
    PUBLICATION_NOT_READY,
    PUBLICATION_REJECTED,
    PUBLICATION_OUTCOME_UNKNOWN,
    CLEANUP_AUTHORIZATION_INVALID,
    CLEANUP_AUTHORIZATION_EXPIRED,
    CLEANUP_AUTHORIZATION_MISMATCH,
    CLEANUP_ACK_REPLAYED;

    public static BimWorkerErrorCode fromWireValue(String wireValue) {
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
            "Unknown BIM worker error code: " + String.valueOf(wireValue)
        );
    }
}
