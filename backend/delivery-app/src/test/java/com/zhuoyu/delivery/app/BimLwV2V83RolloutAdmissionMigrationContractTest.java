package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2V83RolloutAdmissionMigrationContractTest {

    private static final Path V83 = Path.of(
        "src/main/resources/db/migration/"
            + "V83__bim_lw_v2_rollout_admission.sql"
    );

    @Test
    void v83FreezesProviderNeutralCohortsExactAdmissionsAndAppendOnlyDecisions()
        throws Exception {
        assertThat(V83).exists();
        String sql = Files.readString(V83);
        String normalized = sql.replaceAll("\\s+", " ");

        assertThat(sql)
            .contains("CREATE TABLE visualization_bim_lw_rollout_cohorts")
            .contains("CREATE TABLE visualization_bim_lw_rollout_cohort_projects")
            .contains("CREATE TABLE visualization_bim_lw_rollout_admissions")
            .contains("CREATE TABLE visualization_bim_lw_rollout_decisions");
        assertThat(normalized)
            .contains("stage VARCHAR(32)")
            .contains("cohort_version BIGINT UNSIGNED NOT NULL")
            .contains("row_version BIGINT UNSIGNED NOT NULL DEFAULT 0")
            .contains("status IN ('APPROVED', 'PAUSED', 'CLOSED')")
            .contains("stage IN ( 'CANDIDATE', 'PILOT_2', 'PILOT_20', 'PILOT_100', 'GENERAL' )")
            .contains("status IN ('ALLOWED', 'REMOVED')")
            .contains("status IN ('APPROVED', 'PAUSED', 'REVOKED')")
            .contains("FOREIGN KEY (cohort_id, cohort_version, project_id)")
            .contains("FOREIGN KEY ( job_id, project_id, model_id, file_id, revision_id, source_revision_object_id, source_object_version_id, desired_profile, package_schema_version, desired_worker_build_id, desired_converter_version, desired_config_hash, target_generation )")
            .contains("UNIQUE KEY uk_bim_lw_rollout_admission_job (job_id)")
            .contains("UNIQUE KEY uk_bim_lw_rollout_decision_idempotency (idempotency_key)")
            .contains("decision_type IN ( 'COHORT_APPROVED', 'COHORT_PAUSED', 'COHORT_RESUMED', 'COHORT_CLOSED', 'PROJECT_ALLOWED', 'PROJECT_REMOVED', 'ADMISSION_APPROVED', 'ADMISSION_PAUSED', 'ADMISSION_RESUMED', 'ADMISSION_REVOKED' )");
        assertThat(sql.toLowerCase())
            .doesNotContain(
                "bucket",
                "object_key",
                "storage_uri",
                "nas_path",
                "provider_id"
            );
    }
}
