package com.zhuoyu.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class FileShareAsyncPreparationV101MigrationContractTest {

    @Test
    void addsActivationBasedExpiryAndKeepsFailedPreparationInsideTheUniqueScope()
        throws Exception {
        String sql = Files.readString(Path.of(
            "src/main/resources/db/migration/"
                + "V101__file_share_async_preparation_lifecycle.sql"
        ));

        assertThat(sql)
            .contains("requested_expiry_days")
            .contains("preparation_deadline_at")
            .contains("activated_at")
            .contains("PREPARATION_FAILED")
            .contains("ACTIVE", "PENDING_CACHE")
            .contains("active_scope_created_by")
            .contains("expires_at TIMESTAMP NULL")
            .contains("chk_file_share_async_lifecycle")
            .doesNotContain(
                "INSERT IGNORE",
                "DELETE FROM data_file_share_grants",
                "DROP TABLE data_file_share_grants",
                "public_token",
                "object_key",
                "bucket"
            );
    }
}
