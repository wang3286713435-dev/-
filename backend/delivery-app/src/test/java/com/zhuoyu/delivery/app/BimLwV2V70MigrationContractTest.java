package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class BimLwV2V70MigrationContractTest {

    private static final Path V70 = Path.of(
        "src/main/resources/db/migration/V70__bim_lw_v2_publication_preparation.sql"
    );
    private static final Pattern GLOBALLY_UNIQUE_IDEMPOTENCY_KEY = Pattern.compile(
        "(?is)UNIQUE\\s+(?:(?:KEY|INDEX)\\s+\\w+\\s*)?"
            + "\\(\\s*idempotency_key\\s*\\)"
    );

    @Test
    void v70BindsOneOpaqueArtifactBatchPerAttemptAndAddsCompatibleProjectionDescriptors()
        throws Exception {
        assertThat(V70).exists();
        String sql = Files.readString(V70);
        String batchTable = between(
            sql,
            "CREATE TABLE visualization_bim_lw_attempt_artifact_batches",
            ") ENGINE=InnoDB"
        );
        String normalizedSql = sql.replaceAll("\\s+", " ");

        assertThat(normalizedSql)
            .contains(
                "ALTER TABLE data_storage_objects "
                    + "ADD KEY idx_storage_object_uri_digest_id "
                    + "(source_uri_digest, id)"
            );

        assertThat(batchTable)
            .contains("attempt_id BIGINT PRIMARY KEY")
            .contains("job_id BIGINT NOT NULL")
            .contains("batch_handle CHAR(73) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("attempt_handle CHAR(75) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("idempotency_key CHAR(71) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("batch_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL")
            .contains("created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP")
            .contains("UNIQUE KEY uk_bim_lw_batch_handle (batch_handle)")
            .contains("UNIQUE KEY uk_bim_lw_attempt_handle (attempt_handle)")
            .contains("UNIQUE KEY uk_bim_lw_batch_digest (batch_digest)")
            .contains("KEY idx_bim_lw_attempt_batch_scope (job_id, attempt_id)")
            .contains("FOREIGN KEY (job_id, attempt_id)")
            .contains("REFERENCES visualization_bim_lw_attempts (job_id, id)")
            .contains("CHECK (batch_handle REGEXP '^bimbatch_[0-9a-f]{64}$')")
            .contains("CHECK (attempt_handle REGEXP '^bimattempt_[0-9a-f]{64}$')")
            .contains("CHECK (idempotency_key REGEXP '^bimcmd_[0-9a-f]{64}$')")
            .contains("CHECK (batch_digest REGEXP '^[0-9a-f]{64}$')")
            .contains("CHECK (batch_digest = SUBSTRING(batch_handle, 10))")
            .doesNotContain(
                "bucket",
                "object_key",
                "object_version",
                "storage_uri",
                "nas_path",
                "storage_object_id"
            );
        assertThat(GLOBALLY_UNIQUE_IDEMPOTENCY_KEY.matcher(batchTable).find()).isFalse();

        assertThat(normalizedSql)
            .contains("ADD COLUMN component_name VARCHAR(512) NULL")
            .contains("ADD COLUMN component_category VARCHAR(255) NULL")
            .contains("ADD COLUMN component_type VARCHAR(512) NULL")
            .contains("ADD COLUMN floor_name VARCHAR(512) NULL")
            .contains(
                "CONSTRAINT chk_bim_lw_projection_descriptors CHECK ( "
                    + "( component_name IS NULL AND component_category IS NULL "
                    + "AND component_type IS NULL AND floor_name IS NULL ) OR ( "
                    + "component_name IS NOT NULL "
                    + "AND CHAR_LENGTH(TRIM(component_name)) > 0 "
                    + "AND component_category IS NOT NULL "
                    + "AND CHAR_LENGTH(TRIM(component_category)) > 0 "
                    + "AND (component_type IS NULL "
                    + "OR CHAR_LENGTH(TRIM(component_type)) > 0) "
                    + "AND (floor_name IS NULL "
                    + "OR CHAR_LENGTH(TRIM(floor_name)) > 0) ) )"
            );
    }

    private static String between(String value, String start, String end) {
        int startIndex = value.indexOf(start);
        int endIndex = value.indexOf(end, startIndex + start.length());
        assertThat(startIndex).isGreaterThanOrEqualTo(0);
        assertThat(endIndex).isGreaterThan(startIndex);
        return value.substring(startIndex, endIndex);
    }
}
