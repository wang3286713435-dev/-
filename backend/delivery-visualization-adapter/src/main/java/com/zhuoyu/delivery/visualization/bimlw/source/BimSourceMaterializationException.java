package com.zhuoyu.delivery.visualization.bimlw.source;

public final class BimSourceMaterializationException extends RuntimeException {

    private final String code;

    public BimSourceMaterializationException(String code, String safeMessage) {
        super(safeMessage);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
        this.code = code.trim();
    }

    public BimSourceMaterializationException(
        String code,
        String safeMessage,
        Throwable cause
    ) {
        super(safeMessage, cause);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
        this.code = code.trim();
    }

    public String code() {
        return code;
    }
}
