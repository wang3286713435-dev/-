package com.zhuoyu.delivery.datasteward.nas.intake.inventory;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/** Read-only Mac/Linux adapter for the private inventory boundary. No Spring registration is implicit.
 * A composition root must supply separately pinned helper/interpreter paths and an admitted F1 root.
 */
public final class PythonPinnedDirectoryPort implements PinnedDirectoryPort {
    private static final int MAX_REQUEST = 1024 * 1024;
    private static final int MAX_RESPONSE = 2 * 1024 * 1024;
    private static final int MAX_HELPER = 128 * 1024;
    private static final Pattern UNIX_KEY = Pattern.compile("\\(dev=([0-9a-fA-F]+),ino=([0-9]+)\\)");
    private static final AtomicLong THREAD_IDS = new AtomicLong();
    // A blocked JVM NAS stat may ignore interruption. Such a task keeps its slot until
    // it actually exits; zero queue capacity prevents replacement-thread accumulation.
    private static final ThreadPoolExecutor READS = new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS,
        new SynchronousQueue<>(), work -> {
            var thread = new Thread(work, "nas-inventory-native-boundary-" + THREAD_IDS.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    private final ObjectMapper mapper;
    private final Path helper;
    private final String helperSha;
    private final Path python;
    private final String pythonSha;
    private final Duration timeout;
    private final Runnable beforeAdmission;
    private final ProcessStarter processStarter;
    private final ExecutorService reads;
    @FunctionalInterface interface ProcessStarter { Process start(ProcessBuilder builder) throws IOException; }

    public PythonPinnedDirectoryPort(ObjectMapper mapper, Path helper, String helperSha256,
                                     Path python, String pythonSha256, Duration timeout, FileWorkGate gate) {
        this(mapper, helper, helperSha256, python, pythonSha256, timeout, () -> { }, gate);
    }

    // Isolated tests can model an uninterruptible filesystem call; the hook never
    // replaces or bypasses the mandatory admission verification.
    PythonPinnedDirectoryPort(ObjectMapper mapper, Path helper, String helperSha256,
                              Path python, String pythonSha256, Duration timeout, Runnable beforeAdmission, FileWorkGate gate) {
        this(mapper, helper, helperSha256, python, pythonSha256, timeout, beforeAdmission, ProcessBuilder::start, gate);
    }

    PythonPinnedDirectoryPort(ObjectMapper mapper, Path helper, String helperSha256,
                              Path python, String pythonSha256, Duration timeout, Runnable beforeAdmission,
                              ProcessStarter processStarter, FileWorkGate gate) {
        this.mapper = mapper.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.helper = helper;
        this.helperSha = helperSha256;
        this.python = python;
        this.pythonSha = pythonSha256;
        this.timeout = timeout;
        this.beforeAdmission = java.util.Objects.requireNonNull(beforeAdmission);
        this.processStarter = java.util.Objects.requireNonNull(processStarter);
        this.reads = java.util.Objects.requireNonNull(gate).trackedExecutor(READS, FileWorkGate.Kind.SOURCE_IO);
    }

    @Override public DirectoryPage read(AdmittedRoot root, String relative, List<Ancestor> ancestors,
                                        String after, int limit, int maxChildren) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new ReadFailure(Failure.CANCELLED);
        require(timeout != null && !timeout.isNegative() && !timeout.isZero()
            && timeout.compareTo(Duration.ofSeconds(60)) <= 0, Failure.PINNING_UNSUPPORTED);
        require(ancestors != null && ancestors.size() <= 128, Failure.INVALID_CHECKPOINT);
        List<Ancestor> fixedAncestors;
        try { fixedAncestors = List.copyOf(ancestors); }
        catch (RuntimeException invalid) { throw new ReadFailure(Failure.INVALID_CHECKPOINT); }
        java.util.concurrent.Future<DirectoryPage> work;
        try { work = reads.submit(() -> performRead(root, relative, fixedAncestors, after, limit, maxChildren)); }
        catch (RejectedExecutionException busy) { throw new ReadFailure(Failure.SOURCE_UNAVAILABLE); }
        try {
            return work.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ReadFailure(Failure.CANCELLED);
        } catch (TimeoutException timeout) {
            throw new ReadFailure(Failure.SOURCE_UNAVAILABLE);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof ReadFailure rejected) throw rejected;
            throw new ReadFailure(Failure.SOURCE_UNAVAILABLE);
        } finally { if (!work.isDone()) work.cancel(true); }
    }

    private DirectoryPage performRead(AdmittedRoot root, String relative, List<Ancestor> ancestors,
                                      String after, int limit, int maxChildren) throws IOException {
        try {
            byte[] code = verifiedCode(helper, helperSha, false, MAX_HELPER);
            verifiedCode(python, pythonSha, true, 64 * 1024 * 1024);
            beforeAdmission.run();
            require(!Thread.currentThread().isInterrupted(), Failure.CANCELLED);
            var admitted = verifyAdmission(root);
            require(validRelative(relative) && validNameOrNull(after) && limit > 0 && limit <= 500
                && maxChildren > 0 && maxChildren <= 1_000_000 && ancestors != null && ancestors.size() <= 128,
                Failure.INVALID_PAGE);
            var request = new LinkedHashMap<String, Object>();
            request.put("version", 1);
            request.put("authority", root.authority().toString());
            request.put("root", root.root().toString());
            request.put("authorityIdentity", root.authorityIdentity());
            request.put("rootIdentity", root.rootIdentity());
            request.put("authorityDev", admitted.authority().device());
            request.put("authorityIno", admitted.authority().inode());
            request.put("rootDev", admitted.root().device());
            request.put("rootIno", admitted.root().inode());
            request.put("relativeDirectory", relative);
            var ancestorValues = new ArrayList<Map<String, Object>>();
            for (var ancestor : ancestors) {
                require(ancestor != null && validRelative(ancestor.relativeDirectory()) && ancestor.stamp() != null
                    && digest(ancestor.stamp().identity()) && ancestor.stamp().modifiedAt() != null, Failure.INVALID_CHECKPOINT);
                ancestorValues.add(Map.of("relativeDirectory", ancestor.relativeDirectory(), "stamp",
                    Map.of("identity", ancestor.stamp().identity(), "modifiedAt", instantValue(ancestor.stamp().modifiedAt()))));
            }
            request.put("ancestors", ancestorValues);
            request.put("afterName", after);
            request.put("limit", limit);
            request.put("maxChildren", maxChildren);
            request.put("timeoutSeconds", Math.max(1, (timeout.toMillis() + 999) / 1000));
            byte[] payload = mapper.writeValueAsBytes(request);
            require(payload.length <= MAX_REQUEST, Failure.INVALID_CHECKPOINT);
            var result = execute(code, payload);
            DirectoryPage page = decode(result, root, after, limit, maxChildren);
            // Repeat the full F1 creation-time/file-store check after the native operation.
            // The native helper binds to the dev/inode derived from the SAME earlier stat.
            beforeAdmission.run();
            require(!Thread.currentThread().isInterrupted(), Failure.CANCELLED);
            require(verifyAdmission(root).equals(admitted), Failure.SOURCE_CHANGED);
            return page;
        } catch (ReadFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            // Filesystem and process exception messages can contain private physical paths.
            throw new ReadFailure(Failure.SOURCE_UNAVAILABLE);
        }
    }

    private ProcessResult execute(byte[] code, byte[] payload) throws IOException {
        // Execute the bytes that were hashed, not a path that could change after verification.
        var builder = new ProcessBuilder(python.toString(), "-I", "-S", "-c", new String(code, StandardCharsets.UTF_8));
        builder.environment().clear();
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = processStarter.start(builder);
        var io = new FutureTask<ProcessResult>(() -> {
            try (var input = process.getOutputStream()) { input.write(payload); }
            byte[] response;
            try (var output = process.getInputStream()) { response = readBounded(output, MAX_RESPONSE); }
            int exit = process.waitFor();
            return new ProcessResult(exit, response);
        });
        Thread reader = Thread.ofVirtual().name("nas-inventory-native-io").start(io);
        try {
            return io.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ReadFailure(Failure.CANCELLED);
        } catch (TimeoutException timeout) {
            throw new ReadFailure(Failure.SOURCE_UNAVAILABLE);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof ReadFailure rejected) throw rejected;
            throw new ReadFailure(Failure.SOURCE_UNAVAILABLE);
        } finally {
            // SIGKILL is a request, not proof of exit (a NAS kernel read may be stuck).
            // The outer caller already has its deadline. Keep this bounded execution
            // slot until the child really exits; otherwise repeated timeouts can fork
            // an unbounded number of still-alive native readers.
            boolean interrupted = Thread.interrupted();
            try {
                if (process.isAlive()) process.destroyForcibly();
                io.cancel(true);
                reader.interrupt();
                while (process.isAlive()) {
                    try { process.waitFor(); }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
                try { process.getOutputStream().close(); } catch (IOException ignored) { }
                try { process.getInputStream().close(); } catch (IOException ignored) { }
            } finally {
                // Future cancellation and process exit do not prove the Java reader exited.
                while (reader.isAlive()) {
                    try { reader.join(); }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private DirectoryPage decode(ProcessResult result, AdmittedRoot root, String after, int limit, int maxChildren)
        throws IOException {
        try {
            JsonNode value = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readValue(result.output());
            require(value != null && value.isObject() && value.path("ok").isBoolean(), Failure.INVALID_PAGE);
            if (!value.path("ok").booleanValue()) {
                require(exactFields(value, Set.of("ok", "reason")) && result.exit() != 0 && value.path("reason").isTextual(), Failure.INVALID_PAGE);
                Failure reason;
                try { reason = Failure.valueOf(value.path("reason").textValue()); }
                catch (IllegalArgumentException unknown) { reason = Failure.INVALID_PAGE; }
                throw new ReadFailure(reason);
            }
            require(result.exit() == 0 && exactFields(value, Set.of("ok", "page")), Failure.INVALID_PAGE);
            JsonNode page = value.path("page");
            require(exactFields(page, Set.of("authorityIdentity", "rootIdentity", "stamp", "listingDigest", "childCount", "entries", "exhausted")), Failure.INVALID_PAGE);
            require(root.authorityIdentity().equals(text(page, "authorityIdentity"))
                && root.rootIdentity().equals(text(page, "rootIdentity")), Failure.SOURCE_CHANGED);
            String listing = text(page, "listingDigest");
            require(digest(listing) && page.path("exhausted").isBoolean() && page.path("entries").isArray(), Failure.INVALID_PAGE);
            long count = number(page, "childCount");
            require(count >= 0 && count <= maxChildren && page.path("entries").size() <= limit, Failure.INVALID_PAGE);
            var entries = new ArrayList<Node>();
            String previous = after;
            for (var item : page.path("entries")) {
                require(exactFields(item, Set.of("name", "kind", "sizeBytes", "modifiedAt", "identity", "sameStore")), Failure.INVALID_PAGE);
                String name = text(item, "name");
                require(validName(name) && (previous == null || previous.compareTo(name) < 0), Failure.INVALID_PAGE);
                Kind kind = Kind.valueOf(text(item, "kind"));
                long size = number(item, "sizeBytes");
                String identity = item.path("identity").isNull() ? null : text(item, "identity");
                require(size >= 0 && item.path("sameStore").isBoolean()
                    && (kind == Kind.FILE || kind == Kind.DIRECTORY ? digest(identity) : identity == null), Failure.INVALID_PAGE);
                entries.add(new Node(name, kind, size, instant(item.path("modifiedAt")), identity, item.path("sameStore").booleanValue()));
                previous = name;
            }
            boolean exhausted = page.path("exhausted").booleanValue();
            require(entries.size() <= count && (exhausted || entries.size() == limit), Failure.INVALID_PAGE);
            return new DirectoryPage(root.authorityIdentity(), root.rootIdentity(), directoryStamp(page.path("stamp")),
                listing, count, entries, exhausted);
        } catch (ReadFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw new ReadFailure(Failure.INVALID_PAGE);
        }
    }

    private AdmissionBinding verifyAdmission(AdmittedRoot root) throws IOException {
        require(root != null && root.admissionId() != null && !root.admissionId().isBlank()
            && digest(root.authorityIdentity()) && digest(root.rootIdentity())
            && root.storeName() != null && !root.storeName().isBlank() && root.storeType() != null && !root.storeType().isBlank()
            && canonical(root.authority()) && canonical(root.root()) && root.root().startsWith(root.authority())
            && !root.root().equals(root.authority()), Failure.SOURCE_CHANGED);
        var authority = binding(root.authority());
        var directory = binding(root.root());
        for (Path path : List.of(root.authority(), root.root())) {
            var store = Files.getFileStore(path);
            require(root.storeName().equals(store.name()) && root.storeType().equals(store.type()), Failure.CROSS_STORE);
        }
        require(authority.device() == directory.device(), Failure.CROSS_STORE);
        String authorityDigest = rootDigest(root.storeName() + "\0" + root.storeType(), authority);
        require(root.authorityIdentity().equals(authorityDigest)
            && root.rootIdentity().equals(rootDigest(authorityDigest, directory)), Failure.SOURCE_CHANGED);
        return new AdmissionBinding(authority, directory);
    }

    private static FileBinding binding(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        require(attributes.isDirectory() && !attributes.isSymbolicLink() && attributes.fileKey() != null
            && attributes.creationTime().toInstant().isAfter(Instant.EPOCH), Failure.SOURCE_CHANGED);
        String key = attributes.fileKey().toString();
        var match = UNIX_KEY.matcher(key);
        require(match.matches(), Failure.PINNING_UNSUPPORTED);
        try {
            long device = Long.parseUnsignedLong(match.group(1), 16);
            long inode = Long.parseUnsignedLong(match.group(2));
            require(device >= 0 && inode >= 0, Failure.PINNING_UNSUPPORTED);
            return new FileBinding(key, attributes.creationTime().toInstant(), device, inode);
        } catch (NumberFormatException unsupported) { throw new ReadFailure(Failure.PINNING_UNSUPPORTED); }
    }

    private static String rootDigest(String parent, FileBinding binding) throws IOException {
        return sha256(("nas-root-v1\0" + parent + "\0" + binding.fileKey() + "\0" + binding.createdAt()).getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] verifiedCode(Path path, String checksum, boolean executable, int maximum) throws IOException {
        require(digest(checksum) && canonical(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            && (!executable || Files.isExecutable(path)), Failure.PINNING_UNSUPPORTED);
        var permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
        require(!permissions.contains(PosixFilePermission.GROUP_WRITE) && !permissions.contains(PosixFilePermission.OTHERS_WRITE), Failure.PINNING_UNSUPPORTED);
        byte[] code;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { code = readBounded(input, maximum); }
        require(checksum.equals(sha256(code)), Failure.PINNING_UNSUPPORTED);
        return code;
    }

    private static byte[] readBounded(InputStream input, int maximum) throws IOException {
        byte[] result = input.readNBytes(maximum + 1);
        require(result.length <= maximum, Failure.INVALID_PAGE);
        return result;
    }
    private static boolean canonical(Path path) throws IOException {
        return path != null && path.isAbsolute() && path.normalize().equals(path) && path.toRealPath().equals(path);
    }
    private static boolean validRelative(String value) {
        if (value == null || value.length() > 16384 || value.startsWith("/") || value.endsWith("/")) return false;
        if (value.isEmpty()) return true;
        String[] parts = value.split("/", -1);
        return parts.length <= 128 && java.util.Arrays.stream(parts).allMatch(PythonPinnedDirectoryPort::validName);
    }
    private static boolean validNameOrNull(String value) { return value == null || validName(value); }
    private static boolean validName(String value) {
        if (value == null || value.isEmpty() || value.equals(".") || value.equals("..") || value.contains("/") || value.indexOf('\0') >= 0) return false;
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (Character.isHighSurrogate(c)) { if (++index >= value.length() || !Character.isLowSurrogate(value.charAt(index))) return false; }
            else if (Character.isLowSurrogate(c)) return false;
        }
        return value.getBytes(StandardCharsets.UTF_8).length <= 4096;
    }
    private static DirectoryStamp directoryStamp(JsonNode value) throws IOException {
        require(exactFields(value, Set.of("identity", "modifiedAt")) && digest(text(value, "identity")), Failure.INVALID_PAGE);
        return new DirectoryStamp(text(value, "identity"), instant(value.path("modifiedAt")));
    }
    private static Instant instant(JsonNode value) throws IOException {
        require(exactFields(value, Set.of("epochSecond", "nano")), Failure.INVALID_PAGE);
        long seconds = number(value, "epochSecond"), nanos = number(value, "nano");
        require(nanos >= 0 && nanos < 1_000_000_000, Failure.INVALID_PAGE);
        return Instant.ofEpochSecond(seconds, nanos);
    }
    private static Map<String, Object> instantValue(Instant value) { return Map.of("epochSecond", value.getEpochSecond(), "nano", value.getNano()); }
    private static String text(JsonNode value, String name) throws IOException {
        require(value.path(name).isTextual(), Failure.INVALID_PAGE);
        return value.path(name).textValue();
    }
    private static long number(JsonNode value, String name) throws IOException {
        require(value.path(name).isIntegralNumber() && value.path(name).canConvertToLong(), Failure.INVALID_PAGE);
        return value.path(name).longValue();
    }
    private static boolean exactFields(JsonNode value, Set<String> keys) {
        if (!value.isObject() || value.size() != keys.size()) return false;
        for (String name : keys) if (!value.has(name)) return false;
        return true;
    }
    private static String sha256(byte[] value) throws IOException {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IOException("SHA256_UNAVAILABLE"); }
    }
    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static void require(boolean condition, Failure reason) throws ReadFailure { if (!condition) throw new ReadFailure(reason); }
    private record FileBinding(String fileKey, Instant createdAt, long device, long inode) { }
    private record AdmissionBinding(FileBinding authority, FileBinding root) { }
    private record ProcessResult(int exit, byte[] output) { }
}
