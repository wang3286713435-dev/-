package com.zhuoyu.delivery.datasteward.storage.port;

/**
 * One in-flight Range authorization.
 *
 * <p>Closing without {@link #complete()} permanently invalidates the source
 * grant, so a partial or failed Range cannot be skipped or resumed.</p>
 */
public interface ExactSourceRangePermit extends AutoCloseable {

    void complete();

    @Override
    void close();
}
