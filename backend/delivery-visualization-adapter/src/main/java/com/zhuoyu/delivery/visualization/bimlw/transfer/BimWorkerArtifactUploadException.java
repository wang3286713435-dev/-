package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import java.util.Objects;

/** Stable, non-disclosing failure at the remote artifact-upload boundary. */
public final class BimWorkerArtifactUploadException extends RuntimeException {

    private final BimWorkerErrorCode code;

    public BimWorkerArtifactUploadException(
        BimWorkerErrorCode code,
        String safeMessage
    ) {
        super(requireSafeMessage(safeMessage));
        this.code = Objects.requireNonNull(code, "code");
    }

    public BimWorkerArtifactUploadException(
        BimWorkerErrorCode code,
        String safeMessage,
        Throwable cause
    ) {
        super(requireSafeMessage(safeMessage), cause);
        this.code = Objects.requireNonNull(code, "code");
    }

    public BimWorkerErrorCode code() {
        return code;
    }

    private static String requireSafeMessage(String value) {
        String safe = Objects.requireNonNull(value, "safeMessage").trim();
        if (safe.isEmpty()
            || safe.length() > 512
            || safe.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("safeMessage is invalid");
        }
        return safe;
    }
}
