package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class FilePlatformAssetCodeV102MigrationContractTest {

    private static final Path V102 = Path.of(
        "src/main/resources/db/migration/V102__datahub_file_platform_asset_codes.sql"
    );

    @Test
    void v102CreatesOneImmutableAuthoritativeCodePerFileWithoutGeneratingValues() throws Exception {
        assertThat(V102).exists();
        String sql = Files.readString(V102);

        assertThat(sql)
            .contains("CREATE TABLE data_file_platform_asset_codes")
            .contains("platform_asset_code")
            .contains("uk_file_platform_asset_code_file")
            .contains("uk_file_platform_asset_code_value")
            .contains("FOREIGN KEY (project_id, file_id)")
            .contains("REFERENCES data_file_resources (project_id, id)")
            .contains("CHARACTER SET ascii COLLATE ascii_bin")
            .contains("CHECK (platform_asset_code REGEXP")
            .doesNotContain(
                "INSERT INTO data_file_platform_asset_codes",
                "UPDATE data_file_resources",
                "project_code_prefix",
                "component_local_code"
            );
    }
}
