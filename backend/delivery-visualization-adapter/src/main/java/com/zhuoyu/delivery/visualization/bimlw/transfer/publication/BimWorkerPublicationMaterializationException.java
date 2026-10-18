package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

/** Safe classification for remote candidate materialization failures. */
public final class BimWorkerPublicationMaterializationException
    extends RuntimeException {

    private final String code;
    private final boolean deterministic;

    BimWorkerPublicationMaterializationException(
        String code,
        boolean deterministic,
        RuntimeException cause
    ) {
        super("remote BIM candidate materialization failed", cause);
        this.code = code;
        this.deterministic = deterministic;
    }

    public String code() {
        return code;
    }

    public boolean deterministic() {
        return deterministic;
    }

    static BimWorkerPublicationMaterializationException rejected(
        String code
    ) {
        return new BimWorkerPublicationMaterializationException(
            code,
            true,
            new IllegalArgumentException(code)
        );
    }

    static BimWorkerPublicationMaterializationException retryable(
        String code,
        Exception cause
    ) {
        RuntimeException safeCause = cause instanceof RuntimeException runtime
            ? runtime
            : new IllegalStateException(code, cause);
        return new BimWorkerPublicationMaterializationException(
            code,
            false,
            safeCause
        );
    }
}
