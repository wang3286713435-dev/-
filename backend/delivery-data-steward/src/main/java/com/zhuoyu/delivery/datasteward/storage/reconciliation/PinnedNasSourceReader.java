package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.require;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Uses POSIX directory descriptors on hosts where Java SecureDirectoryStream is unavailable. */
@Component
class PinnedNasSourceReader {

    private static final Pattern UNIX_FILE_KEY = Pattern.compile("\\(dev=([0-9a-fA-F]{1,16}),ino=(0|[1-9][0-9]{0,19})\\)");
    private static final BigInteger MAX_UNSIGNED_LONG = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

    private final ObjectMapper mapper;
    private final String helperPath;
    private final String helperSha;
    private final String pythonPath;
    private final String pythonSha;

    PinnedNasSourceReader(ObjectMapper mapper,
        @Value("${delivery.storage.governance.secure-source-reader:}") String helperPath,
        @Value("${delivery.storage.governance.secure-source-reader-sha256:}") String helperSha,
        @Value("${delivery.storage.governance.python-executable:}") String pythonPath,
        @Value("${delivery.storage.governance.python-executable-sha256:}") String pythonSha) {
        this.mapper = mapper;
        this.helperPath = helperPath;
        this.helperSha = helperSha;
        this.pythonPath = pythonPath;
        this.pythonSha = pythonSha;
    }

    InputStream open(Path root, Path file, long size, long mtimeMillis) throws IOException {
        return open(root, file, size, mtimeMillis, SameContentReadRepairPolicy.MAX_BYTES);
    }

    InputStream open(Path root, Path file, long size, long mtimeMillis, long maxBytes) throws IOException {
        return open(root, file, size, mtimeMillis, maxBytes, false);
    }

    /** Intake has an explicit caller-qualified size bound; repair keeps its legacy policy. */
    InputStream openForIntake(Path root, Path file, long size, long mtimeMillis, long maxBytes) throws IOException {
        return open(root, file, size, mtimeMillis, maxBytes, true);
    }

    /** Uses only the caller-validated frozen attributes, never a fresh pathname identity. */
    InputStream openForIntake(Path root, Path file, long size, long mtimeMillis, long maxBytes,
        Path authority, BasicFileAttributes authorityAttributes, BasicFileAttributes rootAttributes,
        BasicFileAttributes fileAttributes) throws IOException {
        require(root != null && file != null && authority != null
            && authority.isAbsolute() && authority.normalize().equals(authority)
            && root.isAbsolute() && root.normalize().equals(root) && root.startsWith(authority)
            && file.isAbsolute() && file.normalize().equals(file) && file.startsWith(root) && !file.equals(root)
            && size >= 0 && maxBytes > 0 && size <= maxBytes,
            "READ_REPAIR_SOURCE_OUTSIDE_MAPPING");
        require(authorityAttributes != null && authorityAttributes.isDirectory() && !authorityAttributes.isSymbolicLink()
            && rootAttributes != null && rootAttributes.isDirectory() && !rootAttributes.isSymbolicLink()
            && fileAttributes != null && fileAttributes.isRegularFile() && !fileAttributes.isSymbolicLink()
            && fileAttributes.size() == size && fileAttributes.lastModifiedTime().toMillis() == mtimeMillis,
            "READ_REPAIR_FROZEN_SOURCE_INVALID");
        DeviceInode authorityIdentity = parseIdentity(authorityAttributes);
        DeviceInode rootIdentity = parseIdentity(rootAttributes);
        DeviceInode fileIdentity = parseIdentity(fileAttributes);
        long mtimeNanos;
        try {
            var instant = fileAttributes.lastModifiedTime().toInstant();
            mtimeNanos = Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000_000L), instant.getNano());
        } catch (ArithmeticException overflow) {
            throw SameContentReadRepairPolicy.rejected("READ_REPAIR_FROZEN_SOURCE_INVALID");
        }
        var request = new LinkedHashMap<String, Object>();
        request.put("root", root.toString());
        request.put("path", file.toString());
        request.put("size", size);
        request.put("mtimeMillis", mtimeMillis);
        request.put("rootDev", rootIdentity.dev());
        request.put("rootIno", rootIdentity.ino());
        request.put("fileDev", fileIdentity.dev());
        request.put("fileIno", fileIdentity.ino());
        request.put("purpose", "PROJECT_INTAKE_FROZEN");
        request.put("maxBytes", maxBytes);
        request.put("authority", authority.toString());
        request.put("authorityDev", authorityIdentity.dev());
        request.put("authorityIno", authorityIdentity.ino());
        request.put("mtimeNanos", mtimeNanos);
        return launch(request, verifiedCode(helperPath, helperSha, false), verifiedCode(pythonPath, pythonSha, true));
    }

    static DeviceInode parseIdentity(BasicFileAttributes attributes) {
        require(attributes != null && attributes.fileKey() != null, "READ_REPAIR_FROZEN_IDENTITY_INVALID");
        var match = UNIX_FILE_KEY.matcher(attributes.fileKey().toString());
        require(match.matches(), "READ_REPAIR_FROZEN_IDENTITY_INVALID");
        BigInteger device = new BigInteger(match.group(1), 16);
        BigInteger inode = new BigInteger(match.group(2), 10);
        require(device.compareTo(MAX_UNSIGNED_LONG) <= 0 && inode.compareTo(MAX_UNSIGNED_LONG) <= 0,
            "READ_REPAIR_FROZEN_IDENTITY_INVALID");
        return new DeviceInode(device, inode);
    }

    record DeviceInode(BigInteger dev, BigInteger ino) { }

    private InputStream open(Path root, Path file, long size, long mtimeMillis, long maxBytes,
        boolean intake) throws IOException {
        Path helper = verifiedCode(helperPath, helperSha, false);
        Path python = verifiedCode(pythonPath, pythonSha, true);
        require(file.startsWith(root) && !file.equals(root) && (intake ? size >= 0 : size > 0)
            && maxBytes > 0 && (intake || maxBytes <= 100L * 1024 * 1024) && size <= maxBytes,
            "READ_REPAIR_SOURCE_OUTSIDE_MAPPING");
        var request = new LinkedHashMap<String, Object>();
        request.put("root", root.toString());
        request.put("path", file.toString());
        request.put("size", size);
        request.put("mtimeMillis", mtimeMillis);
        request.put("rootDev", Files.getAttribute(root, "unix:dev", LinkOption.NOFOLLOW_LINKS));
        request.put("rootIno", Files.getAttribute(root, "unix:ino", LinkOption.NOFOLLOW_LINKS));
        request.put("fileDev", Files.getAttribute(file, "unix:dev", LinkOption.NOFOLLOW_LINKS));
        request.put("fileIno", Files.getAttribute(file, "unix:ino", LinkOption.NOFOLLOW_LINKS));
        if (intake) {
            request.put("purpose", "PROJECT_INTAKE");
            request.put("maxBytes", maxBytes);
        }
        return launch(request, helper, python);
    }

    private InputStream launch(LinkedHashMap<String, Object> request, Path helper, Path python) throws IOException {
        byte[] payload = mapper.writeValueAsBytes(request);
        require(payload.length <= 16_384, "READ_REPAIR_SOURCE_SCOPE_TOO_LONG");
        ProcessBuilder builder = new ProcessBuilder(python.toString(), "-I", "-S", helper.toString());
        builder.environment().clear();
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        try (var input = process.getOutputStream()) { input.write(payload); }
        catch (IOException exception) { process.destroyForcibly(); throw exception; }
        return new FilterInputStream(process.getInputStream()) {
            private boolean closed;
            private boolean checked;

            @Override public int read() throws IOException {
                int value = super.read();
                if (value < 0) checkExit();
                return value;
            }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                int count = in.read(bytes, offset, length);
                if (count < 0) checkExit();
                return count;
            }
            private void checkExit() throws IOException {
                if (checked) return;
                try {
                    if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) {
                        process.destroyForcibly();
                        throw new IOException("PINNED_SOURCE_READ_REJECTED");
                    }
                    checked = true;
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                    throw new IOException("PINNED_SOURCE_READ_INTERRUPTED");
                }
            }
            @Override public void close() throws IOException {
                if (closed) return;
                closed = true;
                try { super.close(); checkExit(); }
                finally { if (process.isAlive()) process.destroyForcibly(); }
            }
        };
    }

    private static Path verifiedCode(String value, String checksum, boolean executable) throws IOException {
        require(value != null && !value.isBlank() && checksum != null && checksum.matches("[0-9a-f]{64}"),
            "READ_REPAIR_SECURE_READER_NOT_CONFIGURED");
        Path file = Path.of(value);
        require(file.isAbsolute() && file.normalize().equals(file) && file.toRealPath().equals(file)
            && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            && (!executable || Files.isExecutable(file)), "READ_REPAIR_SECURE_READER_INVALID");
        var permissions = Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS);
        require(!permissions.contains(PosixFilePermission.GROUP_WRITE)
            && !permissions.contains(PosixFilePermission.OTHERS_WRITE), "READ_REPAIR_SECURE_READER_INVALID");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = new byte[64 * 1024];
                int count;
                while ((count = input.read(bytes)) >= 0) if (count > 0) digest.update(bytes, 0, count);
            }
            require(checksum.equals(HexFormat.of().formatHex(digest.digest())), "READ_REPAIR_SECURE_READER_CHANGED");
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
        return file;
    }
}
