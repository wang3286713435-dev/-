package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FilePlatformAssetCodeV102ReleaseOrderGateContractTest {

    private static final Path GATE = Path.of(
        "../../scripts/dev/check-v102-migration-release-order.sh"
    );

    @TempDir
    Path tempDir;

    @Test
    void acceptsV101ThenV102AndRejectsV102Alone() throws Exception {
        Path ordered = Files.createDirectory(tempDir.resolve("ordered"));
        Files.writeString(
            ordered.resolve("V101__file_share_async_preparation_lifecycle.sql"),
            "SELECT 101;"
        );
        Files.writeString(
            ordered.resolve("V102__datahub_file_platform_asset_codes.sql"),
            "SELECT 102;"
        );
        assertThat(run(ordered)).isZero();

        Path missingV101 = Files.createDirectory(tempDir.resolve("missing-v101"));
        Files.writeString(
            missingV101.resolve("V102__datahub_file_platform_asset_codes.sql"),
            "SELECT 102;"
        );
        assertThat(run(missingV101)).isNotZero();
    }

    @Test
    void acceptsRenumberedShareMigrationOnlyAtV103OrLater() throws Exception {
        Path renumbered = Files.createDirectory(tempDir.resolve("renumbered"));
        Files.writeString(
            renumbered.resolve("V102__datahub_file_platform_asset_codes.sql"),
            "SELECT 102;"
        );
        Files.writeString(
            renumbered.resolve("V103__file_share_async_preparation_lifecycle.sql"),
            "SELECT 103;"
        );
        assertThat(run(renumbered)).isZero();

        Path wrongV101 = Files.createDirectory(tempDir.resolve("wrong-v101"));
        Files.writeString(
            wrongV101.resolve("V101__unrelated.sql"),
            "SELECT 101;"
        );
        Files.writeString(
            wrongV101.resolve("V102__datahub_file_platform_asset_codes.sql"),
            "SELECT 102;"
        );
        assertThat(run(wrongV101)).isNotZero();
    }

    private static int run(Path migrationDirectory) throws Exception {
        return new ProcessBuilder("bash", GATE.toString(), migrationDirectory.toString())
            .redirectErrorStream(true)
            .start()
            .waitFor();
    }
}
