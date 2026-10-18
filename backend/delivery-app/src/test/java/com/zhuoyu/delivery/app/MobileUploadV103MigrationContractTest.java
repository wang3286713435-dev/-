package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MobileUploadV103MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V103__miniapp_document_upload_batches.sql"
    );

    @Test
    void onlyWidensDocumentBatchSizeWithoutRewritingHistoricalUploads() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("DROP CHECK chk_mobile_upload_batch_size")
            .contains("kind = 'PHOTO' AND expected_size BETWEEN 1 AND 9")
            .contains("kind = 'PDF' AND expected_size = 1")
            .contains("kind = 'DOCUMENT' AND expected_size BETWEEN 1 AND 9")
            .doesNotContain(
                "UPDATE mobile_file_upload_batches",
                "DELETE FROM mobile_file_upload_batches",
                "INSERT IGNORE",
                "SET FOREIGN_KEY_CHECKS"
            );
    }
}
