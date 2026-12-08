package com.zhuoyu.delivery.datasteward.officepreview;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.apache.pdfbox.Loader;

/** Local-only conversion. macOS sandbox is mandatory; no network or arbitrary document reads. */
public final class BoundedOfficeConverter {
    private final Path executable;
    private final Path workRoot;
    private final Limits limits;
    private final ReentrantLock conversionSlot = new ReentrantLock(true);

    public record Limits(long maxSourceBytes, long maxPdfBytes, long maxWorkspaceBytes, Duration timeout) {
        public Limits {
            if (maxSourceBytes <= 0 || maxPdfBytes <= 0 || maxWorkspaceBytes < maxSourceBytes
                || timeout == null || timeout.isNegative() || timeout.isZero()
                || timeout.compareTo(Duration.ofMinutes(10)) > 0) {
                throw new IllegalArgumentException("Invalid Office limits");
            }
        }
    }
    public record Pdf(byte[] bytes, String checksum, int pages) {
        public Pdf { bytes = bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }
    public BoundedOfficeConverter(Path executable, Path workRoot, Limits limits) {
        this.executable = executable.toAbsolutePath().normalize();
        this.workRoot = workRoot.toAbsolutePath().normalize();
        this.limits = limits;
    }

    public Pdf convert(OfficePreviewSource source, InputStream content, Runnable checkpoint) {
        conversionSlot.lock();
        try (content) {
            return convertBytes(source.extension(), source.checksum(), source.sizeBytes(), content, checkpoint);
        } catch (IOException failure) {
            throw new OfficePreviewException("OFFICE_IO_FAILED");
        } finally {
            conversionSlot.unlock();
        }
    }

    /** Interactive reads share the background converter, without queuing HTTP threads behind it. */
    public Pdf tryConvertSnapshot(String extension, String sha256, long sizeBytes, InputStream content,
        Runnable checkpoint) {
        try (content) {
            if (extension == null || !Set.of("doc", "docx", "xls", "xlsx", "ppt", "pptx").contains(extension)) {
                throw new OfficePreviewException("OFFICE_PREVIEW_UNSUPPORTED");
            }
            if (sizeBytes < 0 || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new OfficePreviewException("OFFICE_SOURCE_CHANGED");
            }
            if (!conversionSlot.tryLock()) throw new OfficePreviewException("OFFICE_PREVIEW_BUSY");
            try {
                return convertBytes(extension, sha256, sizeBytes, content, checkpoint);
            } finally {
                conversionSlot.unlock();
            }
        } catch (IOException failure) {
            throw new OfficePreviewException("OFFICE_IO_FAILED");
        }
    }

    private Pdf convertBytes(String extension, String sha256, long sizeBytes, InputStream content,
        Runnable checkpoint) {
        Path workspace = null;
        Path ipcDirectory = null;
        Process process = null;
        List<ProcessHandle> owned = new ArrayList<>();
        long deadline = System.nanoTime() + limits.timeout().toNanos();
        try {
            if (sizeBytes > limits.maxSourceBytes()) fail("OFFICE_SOURCE_TOO_LARGE");
            checkpoint.run();
            Files.createDirectories(workRoot);
            workspace = Files.createTempDirectory(workRoot, "office-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toRealPath();
            Path input = workspace.resolve("source." + extension);
            MessageDigest digest = OfficePreviewSource.sha256();
            long count = 0;
            try (var output = Files.newOutputStream(input)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = content.read(buffer)) != -1) {
                    checkpoint.run();
                    checkDeadline(deadline);
                    count += read;
                    if (count > limits.maxSourceBytes() || count > sizeBytes) fail("OFFICE_SOURCE_TOO_LARGE");
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                }
            }
            if (count != sizeBytes || !HexFormat.of().formatHex(digest.digest()).equals(sha256)) {
                fail("OFFICE_SOURCE_CHANGED");
            }
            checkSignature(input, extension);
            Path profile = Files.createDirectories(workspace.resolve("profile/user"));
            Files.writeString(profile.resolve("registrymodifications.xcu"), PROFILE);
            // The headless converter needs the macOS CJK fallback in /Library/Fonts.
            Path fontConfig = workspace.resolve("fonts.conf");
            Files.writeString(fontConfig, """
                <fontconfig>
                  <dir>/Library/Fonts</dir>
                  <cachedir prefix="xdg">fontconfig</cachedir>
                </fontconfig>
                """);
            Path output = Files.createDirectory(workspace.resolve("output"));
            Path temporary = Files.createDirectory(workspace.resolve("tmp"));
            // Unix socket paths are limited to 104 bytes on macOS; keep only IPC in a short private directory.
            ipcDirectory = Files.createTempDirectory(Path.of("/private/tmp"), "lo-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toRealPath();
            var command = command(workspace, ipcDirectory, input, output, profile.getParent());
            ProcessBuilder builder = new ProcessBuilder(command).directory(workspace.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().clear();
            builder.environment().put("PATH", "/usr/bin:/bin");
            builder.environment().put("HOME", workspace.toString());
            builder.environment().put("TMPDIR", temporary + "/");
            builder.environment().put("LANG", "en_US.UTF-8");
            builder.environment().put("SAL_USE_VCLPLUGIN", "svp");
            builder.environment().put("FONTCONFIG_FILE", fontConfig.toString());
            process = builder.start();
            owned.add(process.toHandle());
            while (true) {
                process.descendants().forEach(h -> { if (!owned.contains(h)) owned.add(h); });
                checkpoint.run();
                checkDeadline(deadline);
                checkWorkspace(workspace);
                if (process.waitFor(100, TimeUnit.MILLISECONDS)) break;
            }
            if (process.exitValue() != 0) fail("OFFICE_CONVERSION_FAILED");
            checkpoint.run();
            checkDeadline(deadline);
            Path pdf = output.resolve("source.pdf");
            if (!Files.isRegularFile(pdf, LinkOption.NOFOLLOW_LINKS)) fail("OFFICE_DOCUMENT_UNREADABLE");
            long size = Files.size(pdf);
            if (size < 8 || size > limits.maxPdfBytes()) fail("OFFICE_PDF_SIZE_INVALID");
            byte[] bytes = Files.readAllBytes(pdf);
            try (var document = Loader.loadPDF(bytes)) {
                if (document.isEncrypted() || document.getNumberOfPages() < 1
                    || document.getNumberOfPages() > 2000) fail("OFFICE_PDF_INVALID");
                return new Pdf(bytes, OfficePreviewSource.digest(bytes), document.getNumberOfPages());
            }
        } catch (OfficePreviewException failure) {
            throw failure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new OfficePreviewException("OFFICE_CANCELLED");
        } catch (IOException failure) {
            throw new OfficePreviewException("OFFICE_IO_FAILED");
        } finally {
            // Process handles only, never pkill/killall or a PID discovered from another task.
            if (process != null) process.descendants().forEach(h -> { if (!owned.contains(h)) owned.add(h); });
            for (int i = owned.size() - 1; i >= 0; i--) if (owned.get(i).isAlive()) owned.get(i).destroyForcibly();
            if (process != null && process.isAlive()) {
                try { process.waitFor(2, TimeUnit.SECONDS); }
                catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
            removeWorkspace(workspace);
            removeWorkspace(ipcDirectory);
        }
    }

    private List<String> command(Path workspace, Path ipcDirectory, Path input, Path output, Path profile) throws IOException {
        if (!System.getProperty("os.name").startsWith("Mac") || !Files.isExecutable(Path.of("/usr/bin/sandbox-exec"))
            || !Files.isExecutable(executable)) fail("OFFICE_SANDBOX_UNAVAILABLE");
        Path engineRoot = executable.toRealPath();
        // Installed app bundle is the only non-system readable runtime tree.
        while (engineRoot.getParent() != null && !engineRoot.toString().endsWith(".app")) engineRoot = engineRoot.getParent();
        if (!engineRoot.toString().endsWith(".app")) fail("OFFICE_ENGINE_INVALID");
        String sandbox = "(version 1)\n(allow default)\n(deny network*)\n(deny file-read*)\n(deny file-write*)\n"
            + "(allow file-read-metadata)\n(allow file-read* (literal \"/\") (subpath \"/private/etc\") (subpath \"/System\") (subpath \"/usr\") (subpath \"/bin\") (subpath \"/Library/Fonts\")"
            + " (subpath \"/Library/Preferences\") (subpath \"/private/var/db\") (subpath \"/dev\")"
            + " (subpath " + quote(engineRoot) + ") (subpath " + quote(workspace) + "))\n"
            + "(allow file-write* (subpath " + quote(workspace) + ") (literal \"/dev/null\"))\n";
        sandbox += "(allow file-read* file-write* (subpath " + quote(ipcDirectory) + "))\n"
            + "(allow network* (local unix-socket (subpath " + quote(ipcDirectory) + ")))\n";
        for (Path base : List.of(workspace, ipcDirectory, engineRoot)) {
            for (Path parent = base.getParent(); parent != null; parent = parent.getParent()) {
                sandbox += "(allow file-read* (literal " + quote(parent) + "))\n";
            }
        }
        Path policy = workspace.resolve("sandbox.sb");
        Files.writeString(policy, sandbox);
        String filter = switch (input.toString().substring(input.toString().lastIndexOf('.') + 1)) {
            case "doc", "docx" -> "writer_pdf_Export";
            case "xls", "xlsx" -> "calc_pdf_Export";
            default -> "impress_pdf_Export";
        };
        // Hard per-file output and CPU caps inherited by the exact owned converter process.
        return List.of("/bin/sh", "-c", "ulimit -f \"$1\"; ulimit -t \"$2\"; shift 2; exec \"$@\"", "office-limit",
            Long.toString(Math.max(1, limits.maxWorkspaceBytes() / 512)), Long.toString(Math.max(1, limits.timeout().toSeconds())),
            "/usr/bin/sandbox-exec", "-f", policy.toString(), executable.toString(),
            "-env:UserInstallation=" + profile.toUri(), "-env:OSL_SOCKET_PATH=" + ipcDirectory, "--headless", "--nologo", "--nodefault", "--norestore",
            "--convert-to", "pdf:" + filter, "--outdir", output.toString(), input.toString());
    }
    private void checkWorkspace(Path directory) throws IOException {
        final long[] totals = {0, 0};
        Files.walkFileTree(directory, new java.nio.file.SimpleFileVisitor<Path>() {
            private void count() { if (++totals[1] > 20000) fail("OFFICE_WORKSPACE_TOO_LARGE"); }
            @Override public java.nio.file.FileVisitResult preVisitDirectory(Path path, java.nio.file.attribute.BasicFileAttributes attrs) {
                count(); return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override public java.nio.file.FileVisitResult visitFile(Path path, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                count();
                if (attrs.isSymbolicLink()) {
                    // Fontconfig emits same-directory compatibility aliases; never follow them.
                    Path target;
                    try { target = Files.readSymbolicLink(path); }
                    catch (java.nio.file.NoSuchFileException removed) { return java.nio.file.FileVisitResult.CONTINUE; }
                    if (!path.getParent().equals(directory.resolve(".cache/fontconfig")) || target.isAbsolute()
                        || target.getNameCount() != 1 || !target.toString().matches("[a-zA-Z0-9.-]+\\.cache-[0-9]+"))
                        fail("OFFICE_WORKSPACE_INVALID");
                } else if (attrs.isRegularFile()) {
                    totals[0] += attrs.size();
                    if (totals[0] > limits.maxWorkspaceBytes()) fail("OFFICE_WORKSPACE_TOO_LARGE");
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override public java.nio.file.FileVisitResult visitFileFailed(Path path, IOException failure) throws IOException {
                // LibreOffice atomically renames/deletes profile temp files while the process is running.
                if (failure instanceof java.nio.file.NoSuchFileException) return java.nio.file.FileVisitResult.CONTINUE;
                throw failure;
            }
        });
    }
    private static void checkSignature(Path input, String extension) throws IOException {
        byte[] head;
        try (var stream = Files.newInputStream(input)) { head = stream.readNBytes(8); }
        boolean zip = extension.endsWith("x");
        byte[] expected = zip ? new byte[]{0x50, 0x4b, 0x03, 0x04}
            : new byte[]{(byte)0xd0,(byte)0xcf,0x11,(byte)0xe0,(byte)0xa1,(byte)0xb1,0x1a,(byte)0xe1};
        if (head.length < expected.length) fail("OFFICE_FORMAT_MISMATCH");
        for (int i = 0; i < expected.length; i++) if (head[i] != expected[i]) fail("OFFICE_FORMAT_MISMATCH");
    }
    private static void checkDeadline(long deadline) { if (System.nanoTime() > deadline) fail("OFFICE_TIMEOUT"); }
    private static String quote(Path path) { return "\"" + path.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    private static void fail(String code) { throw new OfficePreviewException(code); }
    private static void removeWorkspace(Path workspace) {
        if (workspace == null) return;
        try (var paths = Files.walk(workspace)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException ignored) { /* Never broaden cleanup beyond this random owned directory. */ }
    }
    private static final String PROFILE = """
        <?xml version="1.0" encoding="UTF-8"?>
        <oor:items xmlns:oor="http://openoffice.org/2001/registry">
          <item oor:path="/org.openoffice.Office.Common/Security/Scripting">
            <prop oor:name="DisableMacrosExecution" oor:op="fuse" oor:finalized="true"><value>true</value></prop>
            <prop oor:name="MacroSecurityLevel" oor:op="fuse"><value>3</value></prop>
            <prop oor:name="BlockUntrustedRefererLinks" oor:op="fuse"><value>true</value></prop>
          </item>
          <item oor:path="/org.openoffice.Office.Calc/Content/Update">
            <prop oor:name="Link" oor:op="fuse"><value>0</value></prop>
          </item>
        </oor:items>
        """;
}
