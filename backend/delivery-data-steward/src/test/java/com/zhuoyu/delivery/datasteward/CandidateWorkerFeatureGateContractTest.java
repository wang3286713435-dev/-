package com.zhuoyu.delivery.datasteward;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.datasteward.asset.application.AssetJobWorker;
import com.zhuoyu.delivery.datasteward.storage.StorageObjectificationQueueWorker;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

class CandidateWorkerFeatureGateContractTest {

    @Test
    void assetJobWorkerCanBeDisabledWithoutChangingTheExistingDefault() {
        assertBooleanGate(
            AssetJobWorker.class,
            "delivery.asset.job-worker",
            "enabled"
        );
    }

    @Test
    void objectificationWorkerCanBeDisabledWithoutChangingTheExistingDefault() {
        assertBooleanGate(
            StorageObjectificationQueueWorker.class,
            "delivery.storage.objectification.queue-worker",
            "enabled"
        );
    }

    private static void assertBooleanGate(
        Class<?> workerType,
        String prefix,
        String name
    ) {
        ConditionalOnProperty gate = workerType.getAnnotation(ConditionalOnProperty.class);
        assertThat(gate).isNotNull();
        assertThat(gate.prefix()).isEqualTo(prefix);
        assertThat(gate.name()).containsExactly(name);
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isTrue();
    }
}
