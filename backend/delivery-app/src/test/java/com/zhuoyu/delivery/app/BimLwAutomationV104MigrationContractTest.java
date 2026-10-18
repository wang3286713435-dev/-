package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwAutomationV104MigrationContractTest {

    private static final Path V104 = Path.of(
        "src/main/resources/db/migration/V104__bim_lw_automation_control_plane.sql"
    );

    @Test
    void addsFailClosedPoliciesStablePriorityAndAppendOnlyAudit() throws Exception {
        assertThat(V104).exists();
        String sql = Files.readString(V104);
        assertThat(sql)
            .contains("visualization_bim_lw_global_automation_policy")
            .contains("visualization_bim_lw_project_automation_policies")
            .contains("visualization_bim_lw_automation_policy_decisions")
            .contains("visualization_bim_lw_auto_discovery_events")
            .contains("priority_class")
            .contains("request_origin")
            .contains("first_queued_at")
            .contains("requested_by_user_id")
            .contains("priority_rank")
            .contains("idx_bim_lw_job_stable_claim")
            .contains("'LEGACY'")
            .contains("VALUES (1, 0, 0)")
            .doesNotContain("INSERT IGNORE")
            .doesNotContain("FOREIGN_KEY_CHECKS = 0");
    }
}
