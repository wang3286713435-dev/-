package com.zhuoyu.delivery.datasteward.storage.cleanup;

/** A retired mirror key must be replaced before SDK probe/reuse/PUT, not only at SQL publication. */
public interface NasCopyCleanupKeyRetirementPort {
    boolean retired(String provider,String bucket,String objectKey);
}
