package com.zhuoyu.delivery.visualization.bimlw.artifact;

public final class BimArtifactPackageVerificationException extends RuntimeException {

    private final String code;

    public BimArtifactPackageVerificationException(String code, String message) {
        super(message);
        this.code = code;
    }

    public BimArtifactPackageVerificationException(
        String code,
        String message,
        Throwable cause
    ) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
