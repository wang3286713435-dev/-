package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2V93MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/"
            + "V93__exact_source_pin_and_existing_model_adoption.sql"
    );

    @Test
    void addsAnImmutableExactSourcePinWithoutRewritingLegacyObjects() throws Exception {
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains(
                "ADD COLUMN exact_source_pin VARCHAR(255)",
                "GENERATED ALWAYS AS",
                "WHEN object_version IS NOT NULL AND object_version <> ''",
                "THEN object_version",
                "CONCAT(",
                "'etag:'",
                "LOWER(REPLACE(TRIM(etag), '\"', ''))",
                "idx_storage_object_exact_source_pin"
            )
            .doesNotContain(
                "UPDATE data_storage_objects",
                "ADD COLUMN bucket",
                "ADD COLUMN object_key",
                "INSERT INTO data_storage_objects",
                "DELETE FROM data_storage_objects"
            );
    }
}
