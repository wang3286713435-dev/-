package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import java.util.Objects;

/** Stable, non-disclosing publication/cleanup protocol failure. */
public final class BimWorkerPublicationCleanupException
    extends RuntimeException {

    private final BimWorkerErrorCode code;

    public BimWorkerPublicationCleanupException(
        BimWorkerErrorCode code,
        String safeMessage
    ) {
        super(Objects.requireNonNull(safeMessage, "safeMessage"));
        this.code = Objects.requireNonNull(code, "code");
    }

    public BimWorkerErrorCode code() {
        return code;
    }
}
