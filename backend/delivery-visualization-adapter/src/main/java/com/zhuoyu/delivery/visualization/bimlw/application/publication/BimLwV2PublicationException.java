package com.zhuoyu.delivery.visualization.bimlw.application.publication;

import java.util.Objects;

/**
 * Classifies a candidate publication failure by the only recovery decision the
 * caller may safely make.
 *
 * <p>The public code and message are deliberately stable and contain neither
 * storage paths nor provider diagnostics. The original exception remains the
 * cause for trusted in-process diagnostics.</p>
 */
public final class BimLwV2PublicationException extends RuntimeException {

    private static final String OWNED_FAILURE_CODE =
        "BIM_LW_PUBLICATION_OWNED_FAILURE";
    private static final String OUTCOME_UNKNOWN_CODE =
        "BIM_LW_PUBLICATION_OUTCOME_UNKNOWN";
    private static final String CANDIDATE_REJECTED_CODE =
        "BIM_LW_PUBLICATION_CANDIDATE_REJECTED";
    private static final String OWNERSHIP_LOST_CODE =
        "BIM_LW_PUBLICATION_OWNERSHIP_LOST";

    private final Boundary boundary;
    private final String code;
    private final boolean ownershipLost;
    private final Disposition disposition;

    private BimLwV2PublicationException(
        Boundary boundary,
        String code,
        String message,
        boolean ownershipLost,
        Disposition disposition,
        RuntimeException cause
    ) {
        super(message, Objects.requireNonNull(cause, "cause"));
        this.boundary = Objects.requireNonNull(boundary, "boundary");
        this.code = Objects.requireNonNull(code, "code");
        this.ownershipLost = ownershipLost;
        this.disposition = Objects.requireNonNull(
            disposition,
            "disposition"
        );
    }

    public static BimLwV2PublicationException ownedFailure(
        RuntimeException cause
    ) {
        return new BimLwV2PublicationException(
            Boundary.OWNED_FAILURE,
            OWNED_FAILURE_CODE,
            "BIM-LW candidate publication failed before its outcome became uncertain",
            false,
            Disposition.RETRYABLE,
            cause
        );
    }

    public static BimLwV2PublicationException finalOwnedFailure(
        RuntimeException cause
    ) {
        return new BimLwV2PublicationException(
            Boundary.OWNED_FAILURE,
            CANDIDATE_REJECTED_CODE,
            "BIM-LW candidate publication rejected a deterministic candidate",
            false,
            Disposition.FINAL,
            cause
        );
    }

    public static BimLwV2PublicationException outcomeUnknown(
        RuntimeException cause
    ) {
        return new BimLwV2PublicationException(
            Boundary.OUTCOME_UNKNOWN,
            OUTCOME_UNKNOWN_CODE,
            "BIM-LW candidate publication outcome is unknown",
            false,
            Disposition.RETRYABLE,
            cause
        );
    }

    public static BimLwV2PublicationException ownershipLost(
        RuntimeException cause
    ) {
        return new BimLwV2PublicationException(
            Boundary.OWNED_FAILURE,
            OWNERSHIP_LOST_CODE,
            "BIM-LW candidate publication ownership was lost",
            true,
            Disposition.RETRYABLE,
            cause
        );
    }

    public Boundary boundary() {
        return boundary;
    }

    public String code() {
        return code;
    }

    public boolean ownershipLost() {
        return ownershipLost;
    }

    public Disposition disposition() {
        return disposition;
    }

    public enum Boundary {
        OWNED_FAILURE,
        OUTCOME_UNKNOWN
    }

    public enum Disposition {
        RETRYABLE,
        FINAL
    }
}
