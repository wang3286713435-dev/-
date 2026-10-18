package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class FileDeliveryV94MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/"
            + "V94__file_delivery_trusted_download_reservations.sql"
    );

    @Test
    void addsEncryptedSignedUrlReservationsWithoutRewritingShareHistory() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains(
                "signed_url_envelope",
                "SIGNED_URL_ISSUED",
                "data_file_delivery_internal_download_sessions",
                "idempotency_key_digest",
                "UNIQUE KEY uk_file_delivery_internal_download_idempotency"
            )
            .doesNotContain(
                "UPDATE data_file_share_grants",
                "DELETE FROM data_file_share_download_sessions",
                "bucket",
                "object_key",
                "storage_uri"
            );
    }
}
