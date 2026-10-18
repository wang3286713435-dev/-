package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2PersistenceMigrationContractTest {

    private static final Path V67 = Path.of(
        "src/main/resources/db/migration/V67__bim_lw_v2_persistence_foundation.sql"
    );

    @Test
    void v67DefinesProviderNeutralJobsImmutableArtifactsAndComponentProjection() throws Exception {
        assertThat(V67).exists();
        String sql = Files.readString(V67);

        assertThat(sql)
            .contains("CREATE TABLE visualization_bim_lw_jobs")
            .contains("CREATE TABLE visualization_bim_lw_attempts")
            .contains("CREATE TABLE visualization_bim_lw_artifact_sets")
            .contains("CREATE TABLE visualization_bim_lw_artifact_slots")
            .contains("CREATE TABLE visualization_bim_lw_ready_pointers")
            .contains("CREATE TABLE visualization_bim_lw_outbox")
            .contains("CREATE TABLE visualization_bim_lw_component_projection_headers")
            .contains("CREATE TABLE visualization_bim_lw_component_projection_rows")
            .contains("CREATE TABLE visualization_bim_lw_component_identities")
            .contains("active_job_id BIGINT")
            .contains("UNIQUE KEY uk_bim_lw_attempt_active_job (active_job_id)")
            .contains("manifest_storage_object_id BIGINT NOT NULL")
            .contains("FRAGMENTS_MODEL")
            .contains("PROPERTIES")
            .contains("RELATIONS")
            .contains("COMPONENT_INDEX")
            .contains("MODEL_METADATA")
            .contains("QUALITY_REPORT")
            .contains("THUMBNAIL_IMAGE")
            .contains("PREVIEW_IMAGE")
            .contains("UNIQUE KEY uk_bim_lw_projection_local (artifact_set_id, component_local_id)")
            .contains("UNIQUE KEY uk_bim_lw_projection_source (artifact_set_id, source_stable_id)")
            .contains("UNIQUE KEY uk_bim_lw_outbox_idempotency (idempotency_key)")
            .contains("FOREIGN KEY (storage_object_id) REFERENCES data_storage_objects (id)")
            .contains("FOREIGN KEY (file_id, source_object_version_id)")
            .contains("REFERENCES data_file_object_versions (file_id, id)");

        String jobsTable = between(
            sql,
            "CREATE TABLE visualization_bim_lw_jobs",
            "CREATE TABLE visualization_bim_lw_attempts"
        );
        assertThat(jobsTable)
            .doesNotContain("provider_id")
            .doesNotContain("bucket")
            .doesNotContain("object_key")
            .doesNotContain("storage_uri")
            .doesNotContain("nas_path");

        String slotConstraint = between(
            sql,
            "CONSTRAINT chk_bim_lw_artifact_slot_code",
            ") ENGINE=InnoDB"
        );
        assertThat(slotConstraint).doesNotContain("MANIFEST");
    }

    private static String between(String value, String start, String end) {
        int startIndex = value.indexOf(start);
        int endIndex = value.indexOf(end, startIndex + start.length());
        assertThat(startIndex).isGreaterThanOrEqualTo(0);
        assertThat(endIndex).isGreaterThan(startIndex);
        return value.substring(startIndex, endIndex);
    }
}
