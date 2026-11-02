package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.file.StandardOpenOption;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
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

    @Test
    void frozenIntakeReadsEmptyAndLargeFilesWithTheSuppliedIdentities() throws Exception {
        root = root.toRealPath();
        Path project = Files.createDirectory(root.resolve("project"));
        for (long size : new long[]{0, OVER_LEGACY_LIMIT}) {
            Path file = project.resolve("file-" + size);
            try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                if (size > 0) { channel.position(size - 1); channel.write(ByteBuffer.wrap(new byte[]{7})); }
            }
            var fileAttributes = attributes(file);
            try (var input = reader("nas-objectification-pinned-read.py").openForIntake(project, file,
                size, fileAttributes.lastModifiedTime().toMillis(), Math.max(1, size),
                root, attributes(root), attributes(project), fileAttributes)) {
                long consumed = input.transferTo(java.io.OutputStream.nullOutputStream());
                assertThat(consumed).isEqualTo(size);
            }
        }
    }

    @Test
    void frozenIntakeRejectsReplacementOfAuthorityRootOrSameSizeSameMtimeFile() throws Exception {
        root = root.toRealPath();
        for (String target : new String[]{"authority", "project", "file"}) {
            Path authority = Files.createDirectory(root.resolve("authority-" + target));
            Path project = Files.createDirectory(authority.resolve("project"));
            Path file = Files.writeString(project.resolve("file"), "abc");
            var authorityAttributes = attributes(authority);
            var projectAttributes = attributes(project);
            var fileAttributes = attributes(file);
            if (target.equals("authority")) {
                Path old = root.resolve("old-authority");
                Files.move(authority, old);
                Files.createDirectory(authority);
                Files.move(old.resolve("project"), project);
            } else if (target.equals("project")) {
                Path old = authority.resolve("old-project");
                Files.move(project, old);
                Files.createDirectory(project);
                Files.move(old.resolve("file"), file);
            } else {
                Files.move(file, project.resolve("old-file"));
                Files.writeString(file, "xyz");
                Files.setLastModifiedTime(file, fileAttributes.lastModifiedTime());
            }
            assertThatThrownBy(() -> {
                try (var input = reader().openForIntake(project, file, 3,
                    fileAttributes.lastModifiedTime().toMillis(), 3, authority,
                    authorityAttributes, projectAttributes, fileAttributes)) { input.readAllBytes(); }
            }).isInstanceOf(java.io.IOException.class).hasMessageContaining("PINNED_SOURCE_READ_REJECTED");
        }
    }

    @Test
    void frozenIntakeChecksNanosecondsEvenWhenMillisecondsAreUnchanged() throws Exception {
        root = root.toRealPath();
        Path project = Files.createDirectory(root.resolve("project"));
        Path file = Files.writeString(project.resolve("file"), "abc");
        Files.setLastModifiedTime(file, FileTime.from(1700000000123456000L, TimeUnit.NANOSECONDS));
        var authorityAttributes = attributes(root);
        var projectAttributes = attributes(project);
        var fileAttributes = attributes(file);
        Files.setLastModifiedTime(file, FileTime.from(1700000000123456001L, TimeUnit.NANOSECONDS));
        assertThat(attributes(file).lastModifiedTime().toMillis()).isEqualTo(fileAttributes.lastModifiedTime().toMillis());
        assertThatThrownBy(() -> {
            try (var input = reader().openForIntake(project, file, 3,
                fileAttributes.lastModifiedTime().toMillis(), 3, root,
                authorityAttributes, projectAttributes, fileAttributes)) { input.readAllBytes(); }
        }).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void identityParserPreservesUnsigned64ValuesAndRejectsUnknownForms() throws Exception {
        root = root.toRealPath();
        var base = attributes(root);
        var parsed = PinnedNasSourceReader.parseIdentity(withKey(base,
            "(dev=ffffffffffffffff,ino=18446744073709551615)"));
        assertThat(parsed.dev()).isEqualTo(new BigInteger("18446744073709551615"));
        assertThat(parsed.ino()).isEqualTo(parsed.dev());
        for (String key : new String[]{"(dev=1,ino=-1)", "(dev=10000000000000000,ino=1)",
            "(dev=1,ino=18446744073709551616)", "(dev=1, ino=2)", "unix:dev=1,ino=2"}) {
            assertThatThrownBy(() -> PinnedNasSourceReader.parseIdentity(withKey(base, key)))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        }
    }

    private static BasicFileAttributes attributes(Path path) throws Exception {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static BasicFileAttributes withKey(BasicFileAttributes base, String key) {
        return new BasicFileAttributes() {
            public FileTime lastModifiedTime() { return base.lastModifiedTime(); }
            public FileTime lastAccessTime() { return base.lastAccessTime(); }
            public FileTime creationTime() { return base.creationTime(); }
            public boolean isRegularFile() { return base.isRegularFile(); }
            public boolean isDirectory() { return base.isDirectory(); }
            public boolean isSymbolicLink() { return base.isSymbolicLink(); }
            public boolean isOther() { return base.isOther(); }
            public long size() { return base.size(); }
            public Object fileKey() { return key; }
        };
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
