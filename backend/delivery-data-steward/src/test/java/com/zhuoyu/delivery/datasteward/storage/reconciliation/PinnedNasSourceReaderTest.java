package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PinnedNasSourceReaderTest {

    @TempDir Path root;

    @Test
    void readsOnlyAnExactFileThroughThePinnedHelper() throws Exception {
        root = root.toRealPath();
        Path file = Files.writeString(root.resolve("source"), "isolated source");
        try (var input = reader().open(root, file, Files.size(file), Files.getLastModifiedTime(file).toMillis())) {
            assertThat(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("isolated source");
        }
    }

    static PinnedNasSourceReader reader() throws Exception {
        Path helper = Path.of("../../scripts/ops/native/nas-pinned-read.py").toRealPath();
        Path python = Path.of("/usr/bin/python3").toRealPath();
        return new PinnedNasSourceReader(new ObjectMapper(), helper.toString(), sha(helper), python.toString(), sha(python));
    }

    private static String sha(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
