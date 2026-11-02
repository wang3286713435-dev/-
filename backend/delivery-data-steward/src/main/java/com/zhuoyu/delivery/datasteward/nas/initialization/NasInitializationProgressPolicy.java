package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress;

final class NasInitializationProgressPolicy {
    private NasInitializationProgressPolicy() {}

    static void validate(NasInitializationPhase beforePhase, NasInitializationProgress before,
                         NasInitializationPhase afterPhase, NasInitializationProgress after) {
        if (beforePhase == null || afterPhase == null || before == null || after == null
            || afterPhase.ordinal() < beforePhase.ordinal() || afterPhase.ordinal() > beforePhase.ordinal() + 1
            || afterPhase.ordinal() >= NasInitializationPhase.SWITCH.ordinal()) {
            throw new IllegalArgumentException("NAS_INITIALIZATION_PHASE_INVALID");
        }
        if (java.util.stream.LongStream.of(after.observed(), after.eligible(), after.objectified(),
                after.verified(), after.excluded(), after.waiting(), after.problem(),
                after.observedBytes(), after.verifiedBytes()).anyMatch(value -> value < 0)
            || after.eligible() > after.observed() || after.objectified() > after.eligible()
            || after.verified() > after.objectified() || after.problem() > after.eligible()
            || after.excluded() > after.observed() - after.eligible()
            || after.waiting() > after.observed() - after.eligible() - after.excluded()
            || after.verifiedBytes() > after.observedBytes()
            || after.observed() < before.observed() || after.eligible() < before.eligible()
            || after.objectified() < before.objectified() || after.verified() < before.verified()
            || after.excluded() < before.excluded() || after.observedBytes() < before.observedBytes()
            || after.verifiedBytes() < before.verifiedBytes()) {
            throw new IllegalArgumentException("NAS_INITIALIZATION_PROGRESS_INVALID");
        }
        if (after.inventoryComplete()
            ? after.totalFiles() == null || after.totalBytes() == null || after.totalFiles() < 0 || after.totalBytes() < 0
                || after.verified() > after.totalFiles() || after.verifiedBytes() > after.totalBytes()
            : after.totalFiles() != null || after.totalBytes() != null || after.transferredBytes() != null) {
            throw new IllegalArgumentException("NAS_INITIALIZATION_PROGRESS_INVALID");
        }
        if (before.inventoryComplete() && (!after.inventoryComplete()
            || !java.util.Objects.equals(before.totalFiles(), after.totalFiles())
            || !java.util.Objects.equals(before.totalBytes(), after.totalBytes()))
            || after.transferredBytes() != null && (after.transferredBytes() < 0 || after.transferredBytes() > after.totalBytes())
            || before.transferredBytes() != null && (after.transferredBytes() == null
                || after.transferredBytes() < before.transferredBytes())) {
            throw new IllegalArgumentException("NAS_INITIALIZATION_PROGRESS_INVALID");
        }
    }
}
