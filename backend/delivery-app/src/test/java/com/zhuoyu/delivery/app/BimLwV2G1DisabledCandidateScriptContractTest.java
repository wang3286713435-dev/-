package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2G1DisabledCandidateScriptContractTest {

    @Test
    void disabledCandidateTurnsOffEveryKnownBackgroundEntryAndObservesIt()
        throws Exception {
        String source = Files.readString(Path.of(
            "..", "..", "scripts", "dev", "check-bim-lw2-g1-isolated.sh"
        ));

        assertThat(source)
            .contains(
                "SPRING_TASK_SCHEDULING_ENABLED=false",
                "DELIVERY_ASSET_JOB_WORKER_ENABLED=false",
                "DELIVERY_STORAGE_OBJECTIFICATION_QUEUE_WORKER_ENABLED=false",
                "DELIVERY_MINIO_ENABLED=false",
                "DELIVERY_BIM_LW_ACTIVATION_WORKER=false",
                "DELIVERY_BIM_LW_ACTIVATION_RETRY=false",
                "BIM_LW_G1_DISABLED_OBSERVATION_SECONDS:-90",
                "candidate_process_exited_during_disabled_observation"
            )
            .doesNotContain(
                "DELIVERY_BIM_LW_WORKER_ENABLED",
                "DELIVERY_BIM_LW_RETRY_ENABLED",
                "BIM_LW_WORKER_ENABLED",
                "BIM_LW_RETRY_ENABLED"
            );
    }

    @Test
    void disabledCandidateRequiresTheExactSourceV84Schema() throws Exception {
        String source = Files.readString(Path.of(
            "..", "..", "scripts", "dev", "check-bim-lw2-g1-isolated.sh"
        ));

        assertThat(source)
            .contains("[[ \"${flyway_state}\" == \"84:0\" ]]")
            .contains("fresh_flyway_not_v84")
            .doesNotContain(
                "[[ \"${flyway_state}\" == \"83:0\" ]]",
                "fresh_flyway_not_v83"
            );
    }

    @Test
    void historicalAndCurrentRuntimeGatesDoNotConfuseV83WithV84()
        throws Exception {
        String rollout = Files.readString(Path.of(
            "..", "..", "scripts", "dev",
            "check-bim-lw-v2-rollout-admission.sh"
        ));
        String persistence = Files.readString(Path.of(
            "..", "..", "scripts", "dev",
            "check-bim-lw-v2-persistence.sh"
        ));

        assertThat(rollout)
            .contains(
                "EXPECTED_V83_MIGRATION_COUNT",
                "EXPECTED_V84_MIGRATION_COUNT",
                "83:${EXPECTED_V83_MIGRATION_COUNT}:0",
                "84:${EXPECTED_V84_MIGRATION_COUNT}:0",
                "current-runtime=V84",
                "v84CanonicalFenceBlocksPhysicalVersionReplacementAndLaterClaimRejectsDrift",
                "\"BimLwV2PersistenceMysqlIntegrationTest\": 4",
                "tests=7"
            )
            .doesNotContain("83:${EXPECTED_MIGRATION_COUNT}:0");
        assertThat(persistence)
            .contains(
                "!= '84:0'",
                "fresh-runtime=V1->V84",
                "history-upgrade=V68->V69",
                "BimLwV2PersistenceMysqlIntegrationTest.xml\": (11, 8)",
                "executed=11 skipped=8"
            )
            .doesNotContain("fresh=V1->V70");
    }
}
