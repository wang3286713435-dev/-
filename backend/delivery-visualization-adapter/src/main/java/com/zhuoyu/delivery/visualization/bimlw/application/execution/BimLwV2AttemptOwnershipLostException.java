package com.zhuoyu.delivery.visualization.bimlw.application.execution;

/** Signals that no further attempt mutation or external side effect is safe. */
public final class BimLwV2AttemptOwnershipLostException
    extends RuntimeException {

    public static final String CODE = "BIM_LW_ATTEMPT_OWNERSHIP_LOST";

    public BimLwV2AttemptOwnershipLostException(RuntimeException cause) {
        super("BIM-LW attempt ownership was lost", cause);
    }

    public String code() {
        return CODE;
    }
}
