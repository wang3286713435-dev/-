package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwAttemptProgressV106MigrationContractTest {

    private static final Path V106 = Path.of(
        "src/main/resources/db/migration/"
            + "V106__bim_lw_attempt_progress_telemetry.sql"
    );

    @Test
    void addsFencedMonotonicAttemptProgressWithoutRewritingHistory()
        throws Exception {
        assertThat(V106).exists();
        String sql = Files.readString(V106);
        assertThat(sql)
            .contains("visualization_bim_lw_attempts")
            .contains("detail_phase")
            .contains("progress_basis_points")
            .contains("progress_completed_units")
            .contains("progress_total_units")
            .contains("progress_loaded_bytes")
            .contains("progress_total_bytes")
            .contains("progress_observed_at")
            .contains("progress_row_version")
            .contains("progress_updated_at")
            .contains("PREPARING")
            .contains("PUBLISHING")
            .doesNotContain("UPDATE visualization_bim_lw_attempts")
            .doesNotContain("INSERT IGNORE")
            .doesNotContain("FOREIGN_KEY_CHECKS = 0");
    }
}
