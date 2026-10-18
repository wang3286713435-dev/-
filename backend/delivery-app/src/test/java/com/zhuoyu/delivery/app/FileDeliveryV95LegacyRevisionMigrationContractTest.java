package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class FileDeliveryV95LegacyRevisionMigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/"
            + "V95__objectified_file_revision_closure.sql"
    );

    @Test
    void backfillsOnlyUniquelyProvableObjectifiedFiles() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains(
                "START TRANSACTION",
                "CREATE TEMPORARY TABLE tmp_v95_active_object_rollup",
                "CREATE TEMPORARY TABLE tmp_v95_candidates",
                "CREATE TEMPORARY TABLE tmp_v95_guard",
                "SET @v95_candidate_count = (SELECT COUNT(*) FROM tmp_v95_candidates)",
                "'candidateCount', @v95_candidate_count",
                "OBJECTIFIED:PROVEN-V1:",
                "OBJECTIFICATION_PROVEN",
                "object_version.active = 1",
                "object_version.storage_state = 'OBJECT_STORED'",
                "storage_object.storage_state = 'OBJECT_STORED'",
                "object_version.last_verified_at IS NOT NULL",
                "storage_object.last_verified_at IS NOT NULL",
                "LOWER(object_version.checksum) = LOWER(storage_object.checksum)",
                "object_version.size_bytes = storage_object.size_bytes",
                "file.current_revision_id IS NULL",
                "revision_id IS NULL",
                "binding_id IS NULL",
                "pointer_confirmed = 0",
                "COMMIT"
            )
            .doesNotContain(
                "UPDATE data_file_revisions",
                "DELETE FROM data_file_revisions",
                "INSERT IGNORE",
                "ON DUPLICATE KEY UPDATE",
                "SELECT COUNT(*)\n      FROM data_file_object_versions active_version",
                "SELECT COUNT(*)\n      FROM data_file_object_versions readable_version",
                "bucket",
                "object_key",
                "storage_uri"
            );
    }
}
