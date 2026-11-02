package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PinnedNasSourceReaderTest {

    private static final long OVER_LEGACY_LIMIT = 100L * 1024 * 1024 + 1;

    @TempDir Path root;

    @Test
    void readsOnlyAnExactFileThroughThePinnedHelper() throws Exception {
        root = root.toRealPath();
        Path file = Files.writeString(root.resolve("source"), "isolated source");
        try (var input = reader().open(root, file, Files.size(file), Files.getLastModifiedTime(file).toMillis())) {
            assertThat(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("isolated source");
        }
    }

    @Test
    void intakeReadsAnEmptyFileAndLegacyStillRejectsIt() throws Exception {
        root = root.toRealPath();
        Path file = Files.createFile(root.resolve("empty"));
        long mtime = Files.getLastModifiedTime(file).toMillis();
        try (var input = reader().openForIntake(root, file, 0, mtime, 1)) {
            assertThat(input.read()).isEqualTo(-1);
        }
        assertThatThrownBy(() -> reader().open(root, file, 0, mtime, 100L * 1024 * 1024))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    @Test
    void intakeStreamsBeyondLegacyLimitThroughTheObjectificationHelper() throws Exception {
        root = root.toRealPath();
        Path file = root.resolve("large");
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            channel.position(OVER_LEGACY_LIMIT - 1);
            channel.write(ByteBuffer.wrap(new byte[]{91}));
        }
        long mtime = Files.getLastModifiedTime(file).toMillis();
        try (var input = reader("nas-objectification-pinned-read.py")
            .openForIntake(root, file, OVER_LEGACY_LIMIT, mtime, OVER_LEGACY_LIMIT)) {
            byte[] buffer = new byte[64 * 1024];
            long count = 0;
            int last = -1;
            for (int read; (read = input.read(buffer)) != -1;) {
                if (read > 0) { count += read; last = buffer[read - 1]; }
            }
            assertThat(count).isEqualTo(OVER_LEGACY_LIMIT);
            assertThat(last).isEqualTo(91);
        }
        assertThatThrownBy(() -> reader().open(root, file, OVER_LEGACY_LIMIT, mtime, OVER_LEGACY_LIMIT))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    @Test
    void intakeRequiresAConfiguredPositiveBoundAndRejectsAnOversizedDeclaration() throws Exception {
        root = root.toRealPath();
        Path file = Files.writeString(root.resolve("bounded"), "abc");
        long mtime = Files.getLastModifiedTime(file).toMillis();
        for (long bound : new long[]{-1, 0, 2}) {
            assertThatThrownBy(() -> reader().openForIntake(root, file, 3, mtime, bound))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        }
    }

    @Test
    void intakeRejectsADeclaredSizeMismatchAndASymlinkWithoutReturningBytes() throws Exception {
        root = root.toRealPath();
        Path file = Files.writeString(root.resolve("actual"), "abc");
        long mtime = Files.getLastModifiedTime(file).toMillis();
        try (var input = reader().openForIntake(root, file, 2, mtime, 3)) {
            assertThatThrownBy(input::read).isInstanceOf(java.io.IOException.class);
        } catch (java.io.IOException expectedCloseFailure) {
            assertThat(expectedCloseFailure).hasMessageContaining("PINNED_SOURCE_READ_REJECTED");
        }
        Path link = Files.createSymbolicLink(root.resolve("link"), file);
        try (var input = reader().openForIntake(root, link, 3, mtime, 3)) {
            assertThatThrownBy(input::read).isInstanceOf(java.io.IOException.class);
        } catch (java.io.IOException expectedCloseFailure) {
            assertThat(expectedCloseFailure).hasMessageContaining("PINNED_SOURCE_READ_REJECTED");
        }
    }

    static PinnedNasSourceReader reader() throws Exception {
        return reader("nas-pinned-read.py");
    }

    private static PinnedNasSourceReader reader(String name) throws Exception {
        Path helper = Path.of("../../scripts/ops/native/" + name).toRealPath();
        Path python = Path.of("/usr/bin/python3").toRealPath();
        return new PinnedNasSourceReader(new ObjectMapper(), helper.toString(), sha(helper), python.toString(), sha(python));
    }

    private static String sha(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
