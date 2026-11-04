package com.zhuoyu.delivery.datasteward.nas.metadata;

import java.io.IOException;

/** Safe machine-readable failure; neither body values nor physical paths are included. */
public final class MetadataFailure extends IOException {
    public enum Reason {
        DIRECTORY_NOT_EMPTY, INVALID_DOCUMENT, DOCUMENT_TOO_LARGE, UNSUPPORTED_SCHEMA, INVALID_OPERATION,
        SOURCE_CHANGED, SOURCE_UNAVAILABLE, CROSS_STORE, PINNING_UNSUPPORTED,
        METADATA_NOT_FOUND, EXISTING_CONTENT_CONFLICT, UNSAFE_EXISTING_FILE,
        HELPER_UNTRUSTED, INVALID_RESPONSE, IO_FAILURE, TIMEOUT, CANCELLED, BUSY
    }
    private final Reason reason;
    private final String operationId;
    private final boolean mayHaveWritten;
    public MetadataFailure(Reason reason) { this(reason, null, false); }
    public MetadataFailure(Reason reason, String operationId, boolean mayHaveWritten) {
        super(reason.name()); this.reason = reason; this.operationId = operationId;
        this.mayHaveWritten = mayHaveWritten;
    }
    public Reason reason() { return reason; }
    public String operationId() { return operationId; }
    public boolean mayHaveWritten() { return mayHaveWritten; }
}
