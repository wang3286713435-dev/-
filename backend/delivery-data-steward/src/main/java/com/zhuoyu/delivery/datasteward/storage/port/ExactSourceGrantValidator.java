package com.zhuoyu.delivery.datasteward.storage.port;

/** Validates and consumes one exact source grant inside the read boundary. */
public sealed interface ExactSourceGrantValidator
    permits CanonicalExactSourceGrantService,
        InProcessExactSourceGrantAuthority,
        FailClosedExactSourceGrantValidator {

    static ExactSourceGrantValidator failClosed() {
        return FailClosedExactSourceGrantValidator.INSTANCE;
    }

    void validateDescribe(ExactSourceGrant grant);

    /** Invalidates a grant after a canonical description/read check fails. */
    void invalidate(ExactSourceGrant grant);

    ExactSourceRangePermit authorizeRange(
        ExactSourceGrant grant,
        long offset,
        long length
    );
}
