package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class NasIntakeFailurePolicyTest {
    @org.junit.jupiter.api.Test void exhaustedSourceRescansBecomeAnExplicitFileProblemWithoutAnotherRetryLoop() {
        var decision=NasIntakeFailurePolicy.decide("NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING",0);
        org.assertj.core.api.Assertions.assertThat(decision.state()).isEqualTo("FAILED");
        org.assertj.core.api.Assertions.assertThat(decision.projectBlocked()).isFalse();
        org.assertj.core.api.Assertions.assertThat(decision.consumeFailure()).isFalse();
        org.assertj.core.api.Assertions.assertThat(decision.delaySeconds()).isZero();
    }
    @Test void aBusyLargeFileSlotNeverConsumesTheContentFailureBudget() {
        var waiting=NasIntakeFailurePolicy.decide("NAS_INTAKE_LARGE_FILE_BUSY",2);
        assertThat(waiting.projectBlocked()).isFalse();
        assertThat(waiting.state()).isEqualTo("WAITING");
        assertThat(waiting.consumeFailure()).isFalse();
        assertThat(waiting.delaySeconds()).isEqualTo(30);
    }

    @Test void infrastructureAndChangingSourcesDoNotExhaustTheOrdinaryFileRetryBudget() {
        assertThat(NasIntakeFailurePolicy.decide("STORAGE_CONTENT_SCANNER_UNAVAILABLE",0).projectBlocked()).isTrue();
        var changing=NasIntakeFailurePolicy.decide("STORAGE_CONTENT_SOURCE_CHANGED",2);
        assertThat(changing.consumeFailure()).isFalse();
        assertThat(changing.state()).isEqualTo("WAITING");
        assertThat(NasIntakeFailurePolicy.decide("STORAGE_CONTENT_SAFETY_REJECTED",0).state()).isEqualTo("SECURITY_BLOCKED");
        assertThat(NasIntakeFailurePolicy.decide("STORAGE_MIGRATION_VERIFY_FAILED",1).state()).isEqualTo("WAITING");
        assertThat(NasIntakeFailurePolicy.decide("STORAGE_MIGRATION_VERIFY_FAILED",2).state()).isEqualTo("FAILED");
    }
}
