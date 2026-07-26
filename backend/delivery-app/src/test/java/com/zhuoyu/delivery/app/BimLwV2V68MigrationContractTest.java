package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2V68MigrationContractTest {

    private static final Path V68 = Path.of(
        "src/main/resources/db/migration/V68__bim_lw_v2_scope_and_target_hardening.sql"
    );

    @Test
    void v68BindsProjectionScopeLimitsReadyToVisualAndFreezesDesiredExecutionTarget()
        throws Exception {
        assertThat(V68).exists();
        String sql = Files.readString(V68);

        assertThat(sql)
            .contains("ADD COLUMN project_id BIGINT NULL")
            .contains("ADD COLUMN model_id BIGINT NULL")
            .contains("ADD COLUMN file_id BIGINT NULL")
            .contains("fk_bim_lw_projection_row_set_scope")
            .contains("fk_bim_lw_projection_row_identity_scope")
            .contains("CHECK (readiness_level = 'VISUAL')")
            .contains("desired_worker_build_id")
            .contains("desired_converter_version")
            .contains("desired_config_hash")
            .contains("converter_version")
            .contains("history.execution_target_count > 1")
            .contains("does not retrofit a target FK")
            .contains("uk_bim_lw_job_target_v68")
            .doesNotContain("readiness_level IN ('VISUAL', 'COLLAB')")
            .doesNotContain("fk_bim_lw_attempt_desired_target")
            .doesNotContain("provider_id");
    }
}
