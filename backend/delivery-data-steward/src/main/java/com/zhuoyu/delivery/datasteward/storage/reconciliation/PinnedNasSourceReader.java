package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.require;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Uses POSIX directory descriptors on hosts where Java SecureDirectoryStream is unavailable. */
@Component
class PinnedNasSourceReader {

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
