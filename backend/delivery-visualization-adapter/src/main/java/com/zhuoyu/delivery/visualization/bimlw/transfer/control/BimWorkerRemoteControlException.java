package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import java.util.Objects;

/** Stable, non-disclosing control-plane failure. */
public final class BimWorkerRemoteControlException extends RuntimeException {

    private final BimWorkerErrorCode code;

    public BimWorkerRemoteControlException(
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
