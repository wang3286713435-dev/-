package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2V69MigrationContractTest {

    private static final Path V68 = Path.of(
        "src/main/resources/db/migration/V68__bim_lw_v2_scope_and_target_hardening.sql"
    );
    private static final Path V69 = Path.of(
        "src/main/resources/db/migration/V69__bim_lw_v2_target_generation_hardening.sql"
    );

    @Test
    void v69AddsDurableTargetGenerationAndSupersedesLeasedHistoricalAttempts()
        throws Exception {
        assertThat(V68).exists();
        assertThat(V69).exists();

        String v68 = Files.readString(V68);
        String v69 = Files.readString(V69);

        assertThat(v69)
            .contains("CREATE TEMPORARY TABLE bim_lw_v69_preflight_guard")
            .contains("chk_bim_lw_v69_preflight_clean")
            .contains("DROP TEMPORARY TABLE bim_lw_v69_preflight_guard")
            .contains("target_generation")
            .contains("current_target_generation")
            .contains("ROW_NUMBER() OVER")
            .contains("attempt.status = 'SUPERSEDED'")
            .contains("lease_owner = NULL")
            .contains("lease_expires_at = NULL")
            .contains("DROP INDEX uk_bim_lw_job_target_v68")
            .contains("uk_bim_lw_job_scope_generation")
            .contains("chk_bim_lw_job_target_generation")
            .contains("chk_bim_lw_ready_target_generation");

        assertThat(v69.indexOf("CREATE TEMPORARY TABLE bim_lw_v69_preflight_guard"))
            .isLessThan(v69.indexOf("ALTER TABLE visualization_bim_lw_jobs"));
        assertThat(v69.indexOf("DROP TEMPORARY TABLE bim_lw_v69_preflight_guard"))
            .isLessThan(v69.indexOf("ALTER TABLE visualization_bim_lw_jobs"));

        assertThat(v68)
            .doesNotContain("target_generation")
            .doesNotContain("current_target_generation");
    }
}
