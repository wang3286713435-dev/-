package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class FileShareResolveV100MigrationContractTest {

    @Test
    void reconcilesHistoricalDuplicatesBeforeAddingTheActiveScopeConstraint() throws Exception {
        String sql = Files.readString(Path.of(
            "src/main/resources/db/migration/V100__file_share_resolve_and_extract_code_envelope.sql"
        ));

        assertThat(sql)
            .contains("extract_code_ciphertext")
            .contains("extract_code_nonce")
            .contains("extract_code_key_version")
            .contains("file_share_v100_duplicate_reconciliation")
            .contains("ORDER BY created_at DESC, id DESC")
            .contains("file.share.migration.revoke-duplicate")
            .contains("UPDATE data_file_share_access_sessions")
            .contains("UPDATE data_file_share_download_sessions")
            .contains("active_reference_count = GREATEST")
            .contains("DROP TEMPORARY TABLE file_share_v100_duplicate_reconciliation")
            .contains("uk_file_share_active_scope")
            .contains("ACTIVE", "PENDING_CACHE")
            .doesNotContain("INSERT IGNORE", "DELETE FROM data_file_share_grants",
                "public_token", "object_key", "bucket");
    }
}
