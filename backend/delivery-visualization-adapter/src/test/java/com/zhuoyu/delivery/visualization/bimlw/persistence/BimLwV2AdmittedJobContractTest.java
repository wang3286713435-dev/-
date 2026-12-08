package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2AdmittedJobContractTest {

    @Test
    void freezesAtomicJobAdmissionAndAppendOnlyDecisionSemantics() throws Exception {
        String source = Files.readString(
            Path.of("src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2PublicationRepository.java"),
            StandardCharsets.UTF_8
        );

        assertThat(source)
            .contains("createOrFindAdmittedJob")
            .contains("createOrFindJobInTransaction(command, macTarget)")
            .contains("status.setRollbackOnly()")
            .contains("INSERT INTO visualization_bim_lw_rollout_admissions")
            .contains("'ADMISSION', 'ADMISSION_APPROVED'")
            .contains("cohort.status = 'APPROVED'")
            .contains("rollout_project.status = 'ALLOWED'")
            .doesNotContain("INSERT IGNORE INTO visualization_bim_lw_rollout_admissions")
            .doesNotContain("UPDATE visualization_bim_lw_rollout_decisions");
    }
}
