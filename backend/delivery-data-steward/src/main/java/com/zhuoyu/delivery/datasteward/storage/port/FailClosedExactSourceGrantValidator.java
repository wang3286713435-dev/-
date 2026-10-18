package com.zhuoyu.delivery.datasteward.storage.port;

/** The only worker-off validation boundary; it can never mint a grant. */
final class FailClosedExactSourceGrantValidator
    implements ExactSourceGrantValidator {

    static final FailClosedExactSourceGrantValidator INSTANCE =
        new FailClosedExactSourceGrantValidator();

    private FailClosedExactSourceGrantValidator() {
    }

    @Override
    public void validateDescribe(ExactSourceGrant grant) {
        throw disabled();
    }

    @Override
    public void invalidate(ExactSourceGrant grant) {
        // No authority state exists while the worker is disabled.
    }

    @Override
    public ExactSourceRangePermit authorizeRange(
        ExactSourceGrant grant,
        long offset,
        long length
    ) {
        throw disabled();
    }

    private ExactSourceGrantRejectedException disabled() {
        return new ExactSourceGrantRejectedException(
            "OBJECTIFIED_SOURCE_GRANT_DISABLED",
            "对象化源文件读取授权未启用。"
        );
    }

    @Override
    public String toString() {
        return "ExactSourceGrantValidator[disabled]";
    }
}
