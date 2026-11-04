package com.zhuoyu.delivery.shared.contract.nas;

import java.time.Instant;
import java.util.List;

/** Separate from the V110 source-stability waiting counter; unknown is never zero. */
public record NasInitializationDeferred(boolean available, Long deferredFiles,
    List<NasInitializationDeferredReason> reasons, Instant nextRetryAt, NasInitializationCapacityDetail capacity) {
    public NasInitializationDeferred {
        reasons = List.copyOf(reasons);
    }

    public static NasInitializationDeferred unavailable() {
        return new NasInitializationDeferred(false, null, List.of(), null, null);
    }

    public NasInitializationDeferred withoutAdministration() {
        return new NasInitializationDeferred(available, deferredFiles, reasons, nextRetryAt, null);
    }
}
