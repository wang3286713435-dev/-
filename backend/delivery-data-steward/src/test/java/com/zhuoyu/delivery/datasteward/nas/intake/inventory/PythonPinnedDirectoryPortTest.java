package com.zhuoyu.delivery.datasteward.nas.intake.inventory;

import static org.junit.jupiter.api.Assertions.*;
import static com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.*;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PythonPinnedDirectoryPortTest {
    @TempDir Path temporary;
    private final FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);

    @Test void closedGateRejectsBeforeAnyAdmissionOrProcessWork() {
        for (var mode : List.of(FileWorkGate.Mode.QUIESCENT, FileWorkGate.Mode.DRAINING, FileWorkGate.Mode.RECOVERY_REQUIRED)) {
            var closed = new FileWorkGate(mode);
            var calls = new AtomicInteger();
            var port = new PythonPinnedDirectoryPort(new ObjectMapper(), Path.of("/unread/helper"), "0".repeat(64),
                Path.of("/unread/python"), "0".repeat(64), Duration.ofSeconds(1), calls::incrementAndGet,
                builder -> { calls.incrementAndGet(); throw new java.io.IOException("must not execute"); }, closed);
            var rejected = assertThrows(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                () -> port.read(null, "", List.of(), null, 1, 100));
            assertEquals("PLATFORM_FILE_MAINTENANCE", rejected.getCode());
            assertEquals(0, calls.get());assertEquals(0, closed.snapshot().activeWork());
        }
    }

    @Test void admittedParentMayCompleteNativeReadDuringOrdinaryDrain() throws Exception {
        var root = root();
        try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
            gate.drain();
            assertTrue(adapter(helper(), Duration.ofSeconds(5)).read(root, "", List.of(), null, 1, 100).exhausted());
            assertEquals(FileWorkGate.Mode.DRAINING, gate.snapshot().mode());
        }
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertEquals(0, gate.snapshot().activeWork()));
        assertEquals(FileWorkGate.Mode.QUIESCENT, gate.snapshot().mode());
    }

    @Test void exitedProcessAndCancelledFutureCannotHideAStillRunningVirtualReader() throws Exception {
        var root = root();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cleanup = new CountDownLatch(1);
        var actualReader = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var output = new java.io.InputStream() {
            @Override public int read() {
                actualReader.set(Thread.currentThread()); entered.countDown(); gate.drain();
                boolean interrupted = false;
                while (release.getCount() != 0) {
                    try { release.await(); } catch (InterruptedException ignored) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
                return -1;
            }
            @Override public void close() { cleanup.countDown(); }
        };
        PythonPinnedDirectoryPort.ProcessStarter starter = builder -> new Process() {
            @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
            @Override public java.io.InputStream getInputStream() { return output; }
            @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
            @Override public int waitFor() { return 2; }
            @Override public int exitValue() { return 2; }
            @Override public boolean isAlive() { return false; }
            @Override public void destroy() { }
        };
        var port = new PythonPinnedDirectoryPort(new ObjectMapper(), helper(), hash(Files.readAllBytes(helper())),
            python(), hash(Files.readAllBytes(python())), Duration.ofMillis(200), () -> { }, starter, gate);
        try {
            try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
                assertThrows(ReadFailure.class, () -> port.read(root, "", List.of(), null, 1, 100));
            }
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertTrue(cleanup.await(1, TimeUnit.SECONDS));
            assertTrue(actualReader.get().isAlive());
            await().during(Duration.ofMillis(100)).atMost(Duration.ofSeconds(1)).untilAsserted(() -> {
                assertEquals(FileWorkGate.Mode.DRAINING, gate.snapshot().mode());
                assertEquals(1, gate.snapshot().activeWork());
            });
        } finally {
            release.countDown();
            await().atMost(Duration.ofSeconds(3)).until(() -> actualReader.get() == null || !actualReader.get().isAlive());
            await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertEquals(0, gate.snapshot().activeWork()));
        }
        assertEquals(FileWorkGate.Mode.QUIESCENT, gate.snapshot().mode());
    }

    @Test void callerTimeoutRetainsTheActualBlockedAdmissionChild() throws Exception {
        var root = root();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Runnable blocked = () -> {
            entered.countDown(); gate.drain();
            boolean interrupted = false;
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        };
        var port = new PythonPinnedDirectoryPort(new ObjectMapper(), helper(), hash(Files.readAllBytes(helper())),
            python(), hash(Files.readAllBytes(python())), Duration.ofMillis(200), blocked, gate);
        try {
            try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
                assertEquals(Failure.SOURCE_UNAVAILABLE, assertThrows(ReadFailure.class, () -> port.read(root, "", List.of(), null, 1, 100)).reason());
            }
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertEquals(FileWorkGate.Mode.DRAINING, gate.snapshot().mode());
            assertEquals(1, gate.snapshot().activeWork());
        } finally {
            release.countDown();
            await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertEquals(0, gate.snapshot().activeWork()));
        }
        assertEquals(FileWorkGate.Mode.QUIESCENT, gate.snapshot().mode());
    }
    private Path helper() throws Exception {
        String configured = System.getProperty("native.inventory.helper");
        if (configured != null) return Path.of(configured).toRealPath();
        for (Path base = Path.of("").toAbsolutePath(); base != null; base = base.getParent()) {
            Path candidate = base.resolve("scripts/ops/native/nas-project-inventory.py");
            if (Files.isRegularFile(candidate)) return candidate.toRealPath();
        }
        throw new IllegalStateException("Native inventory test helper is not configured");
    }
    private Path python() throws Exception {
        String fallback = Files.isExecutable(Path.of("/Library/Developer/CommandLineTools/usr/bin/python3"))
            ? "/Library/Developer/CommandLineTools/usr/bin/python3" : "/usr/bin/python3";
        return Path.of(System.getProperty("native.inventory.python", fallback)).toRealPath();
    }
    private PythonPinnedDirectoryPort adapter(Path code, Duration timeout) throws Exception {
        return new PythonPinnedDirectoryPort(new ObjectMapper(), code, hash(Files.readAllBytes(code)),
            python(), hash(Files.readAllBytes(python())), timeout, gate);
    }
    private AdmittedRoot root() throws Exception {
        Path authority = temporary.toRealPath();
        Path root = authority.resolve("项目甲");
        Files.createDirectories(root);
        var store = Files.getFileStore(authority);
        String authorityIdentity = identity(store.name() + "\0" + store.type(), authority);
        return new AdmittedRoot("server-admission", authority, root, authorityIdentity,
            identity(authorityIdentity, root), store.name(), store.type());
    }
    private static String identity(String parent, Path path) throws Exception {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return hash(("nas-root-v1\0" + parent + "\0" + attributes.fileKey() + "\0" + attributes.creationTime().toInstant())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private static String hash(byte[] value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    }

    @Test void realNativePagesPreserveZeroByteUnknownTypesEmptyDirsAndJavaUnicodeOrder() throws Exception {
        var root = root();
        for (String name : List.of("图纸.unknown", "文件.db", "备份.bak", "无后缀", "😀", "\ue000")) {
            Files.write(root.root().resolve(name), name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Files.createFile(root.root().resolve("空文件"));
        Files.createDirectory(root.root().resolve("空目录"));
        List<String> expected;
        try (var files = Files.list(root.root())) { expected = files.map(path -> path.getFileName().toString()).sorted().toList(); }
        var names = new ArrayList<String>();
        String after = null, digest = null;
        DirectoryPage last;
        do {
            // A fresh adapter/process per page verifies that no in-memory cursor is required.
            last = adapter(helper(), Duration.ofSeconds(5)).read(root, "", List.of(), after, 2, 100);
            assertEquals(root.authorityIdentity(), last.authorityIdentity());
            assertEquals(root.rootIdentity(), last.rootIdentity());
            assertEquals(8, last.childCount());
            if (digest != null) assertEquals(digest, last.listingDigest());
            digest = last.listingDigest();
            names.addAll(last.entries().stream().map(Node::name).toList());
            after = last.entries().getLast().name();
        } while (!last.exhausted());
        assertEquals(expected, names);
        var all = adapter(helper(), Duration.ofSeconds(5)).read(root, "", List.of(), null, 500, 100);
        var zero = all.entries().stream().filter(node -> node.name().equals("空文件")).findFirst().orElseThrow();
        assertEquals(0, zero.sizeBytes());
        var empty = all.entries().stream().filter(node -> node.name().equals("空目录")).findFirst().orElseThrow();
        var inside = adapter(helper(), Duration.ofSeconds(5)).read(root, "空目录", List.of(new Ancestor("", all.stamp())), null, 10, 100);
        assertEquals(empty.identity(), inside.stamp().identity());
        assertEquals(empty.modifiedAt(), inside.stamp().modifiedAt());
        assertTrue(inside.exhausted());
        assertEquals(List.of(), inside.entries());
    }

    @Test void rejectsUntrustedAdmissionAndChangedHelperBeforeEnumerating() throws Exception {
        var root = root();
        var falseIdentity = new AdmittedRoot(root.admissionId(), root.authority(), root.root(), root.authorityIdentity(),
            "f".repeat(64), root.storeName(), root.storeType());
        var port = adapter(helper(), Duration.ofSeconds(5));
        assertEquals(Failure.SOURCE_CHANGED, assertThrows(ReadFailure.class,
            () -> port.read(falseIdentity, "", List.of(), null, 10, 100)).reason());
        var wrongCode = new PythonPinnedDirectoryPort(new ObjectMapper(), helper(), "0".repeat(64), python(),
            hash(Files.readAllBytes(python())), Duration.ofSeconds(5), gate);
        assertEquals(Failure.PINNING_UNSUPPORTED, assertThrows(ReadFailure.class,
            () -> wrongCode.read(root, "", List.of(), null, 10, 100)).reason());
    }

    @Test void reportsSymlinkButRejectsTraversingItAndReplacingRoot() throws Exception {
        var root = root();
        var outside = Files.createDirectory(root.authority().resolve("outside"));
        Files.writeString(outside.resolve("secret"), "private");
        Files.createSymbolicLink(root.root().resolve("link"), outside);
        var port = adapter(helper(), Duration.ofSeconds(5));
        var page = port.read(root, "", List.of(), null, 10, 100);
        assertEquals(Kind.SYMBOLIC_LINK, page.entries().getFirst().kind());
        assertThrows(ReadFailure.class, () -> port.read(root, "link", List.of(), null, 10, 100));
        Files.move(root.root(), root.authority().resolve("old-root"));
        Files.createSymbolicLink(root.root(), outside);
        assertThrows(ReadFailure.class, () -> port.read(root, "", List.of(), null, 10, 100));
    }

    @Test void enforcesDeadlineAndOutputBoundWithoutLeakingHelperText() throws Exception {
        var root = root();
        Path slow = root.authority().resolve("slow.py");
        Files.writeString(slow, "import time\ntime.sleep(10)\n");
        var timed = adapter(slow, Duration.ofMillis(250));
        long started = System.nanoTime();
        var error = assertThrows(ReadFailure.class, () -> timed.read(root, "", List.of(), null, 1, 100));
        assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofSeconds(3)) < 0);
        assertEquals(Failure.SOURCE_UNAVAILABLE, error.reason());
        Path noisy = root.authority().resolve("noisy.py");
        Files.writeString(noisy, "import sys\nsys.stdout.write('secret-private-path' * 200000)\n");
        var bounded = adapter(noisy, Duration.ofSeconds(5));
        assertEquals(Failure.INVALID_PAGE, assertThrows(ReadFailure.class,
            () -> bounded.read(root, "", List.of(), null, 1, 100)).reason());
    }

    @Test void rejectsPageLimitsAndTamperedAncestorWithoutFakeCompletion() throws Exception {
        var root = root();
        Files.createDirectory(root.root().resolve("child"));
        Files.createFile(root.root().resolve("file"));
        var port = adapter(helper(), Duration.ofSeconds(5));
        assertEquals(Failure.DIRECTORY_LIMIT, assertThrows(ReadFailure.class,
            () -> port.read(root, "", List.of(), null, 1, 1)).reason());
        var first = port.read(root, "", List.of(), null, 1, 100);
        var wrong = new Ancestor("", new DirectoryStamp("c".repeat(64), first.stamp().modifiedAt()));
        assertEquals(Failure.DIRECTORY_CHANGED, assertThrows(ReadFailure.class,
            () -> port.read(root, "child", List.of(wrong), null, 1, 100)).reason());
        assertThrows(ReadFailure.class, () -> port.read(root, "../outside", List.of(), null, 1, 100));
    }

    @Test void rejectsTrailingProtocolTokensInsteadOfAcceptingFirstSuccessObject() throws Exception {
        var root = root();
        Path corrupt = root.authority().resolve("trailing.py");
        Files.writeString(corrupt, Files.readString(helper()).replace("sys.stdout.buffer.flush()",
            "sys.stdout.buffer.flush(); sys.stdout.write('{}'); sys.stdout.flush()"));
        var port = adapter(corrupt, Duration.ofSeconds(5));
        assertEquals(Failure.INVALID_PAGE, assertThrows(ReadFailure.class,
            () -> port.read(root, "", List.of(), null, 10, 100)).reason());
    }

    @Test void wholeReadDeadlineRetainsBlockedAdmissionSlotsAndRejectsNewWork() throws Exception {
        var root = root();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        Runnable stuckFilesystem = () -> {
            entered.countDown();
            boolean interrupted = false;
            while (true) {
                try { release.await(); break; }
                catch (InterruptedException ignored) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        };
        var port = new PythonPinnedDirectoryPort(new ObjectMapper(), helper(), hash(Files.readAllBytes(helper())),
            python(), hash(Files.readAllBytes(python())), Duration.ofMillis(400), stuckFilesystem, gate);
        try (var callers = Executors.newFixedThreadPool(2)) {
            try {
                var first = callers.submit(() -> assertThrows(ReadFailure.class, () -> port.read(root, "", List.of(), null, 1, 100)));
                var second = callers.submit(() -> assertThrows(ReadFailure.class, () -> port.read(root, "", List.of(), null, 1, 100)));
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                assertEquals(Failure.SOURCE_UNAVAILABLE, first.get(2, TimeUnit.SECONDS).reason());
                assertEquals(Failure.SOURCE_UNAVAILABLE, second.get(2, TimeUnit.SECONDS).reason());
                long started = System.nanoTime();
                assertEquals(Failure.SOURCE_UNAVAILABLE, assertThrows(ReadFailure.class,
                    () -> port.read(root, "", List.of(), null, 1, 100)).reason());
                assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofMillis(200)) < 0);
            } finally { release.countDown(); }
        }
        long until = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (true) {
            try {
                assertTrue(adapter(helper(), Duration.ofSeconds(5)).read(root, "", List.of(), null, 1, 100).exhausted());
                break;
            } catch (ReadFailure busy) {
                if (System.nanoTime() >= until) throw busy;
                Thread.sleep(10);
            }
        }
    }

    @Test void realNativeReaderAndPersistedCodecCompleteBothTraversalsAcrossRestarts() throws Exception {
        var root = root();
        Files.createDirectories(root.root().resolve("空目录"));
        Files.createDirectories(root.root().resolve("模型/空层"));
        for (var file : java.util.Map.of("业务.db", 1, "无后缀", 2, "零字节", 0, "图纸.unknown", 3,
            "😀", 1, "\ue000", 1, "模型/楼层.osgb", 4).entrySet()) {
            Files.write(root.root().resolve(file.getKey()), new byte[file.getValue()]);
        }
        Files.createDirectories(root.root().resolve("#recycle"));
        Files.writeString(root.root().resolve("#recycle/should-not-be-traversed"), "excluded");
        Files.createFile(root.root().resolve(".DS_Store"));
        Files.createFile(root.root().resolve("~$sheet.xlsx"));
        Files.createSymbolicLink(root.root().resolve("外部链接"), root.authority());
        var first = new ResumableNasInventoryReader(adapter(helper(), Duration.ofSeconds(5)), ResumableNasInventoryReader.Limits.defaults());
        Path persisted = root.authority().resolve("private-checkpoint.bin");
        Files.write(persisted, InventoryCheckpointCodec.encode(first.begin(root)));
        var entries = new ArrayList<ResumableNasInventoryReader.Entry>();
        ResumableNasInventoryReader.Page finalPage = null;
        int verificationSteps = 0;
        for (int index = 0; index < 100; index++) {
            var restarted = new ResumableNasInventoryReader(adapter(helper(), Duration.ofSeconds(5)), ResumableNasInventoryReader.Limits.defaults());
            var checkpoint = InventoryCheckpointCodec.decode(Files.readAllBytes(persisted));
            var page = restarted.next(root, checkpoint, 2, () -> false);
            assertNotEquals(ResumableNasInventoryReader.Status.INCOMPLETE, page.status(), () -> "Unexpected " + page.failure());
            entries.addAll(page.entries());
            Files.write(persisted, InventoryCheckpointCodec.encode(page.checkpoint()));
            if (page.status() == ResumableNasInventoryReader.Status.VERIFYING) verificationSteps++;
            if (page.status() == ResumableNasInventoryReader.Status.COMPLETE) { finalPage = page; break; }
        }
        assertNotNull(finalPage);
        assertTrue(verificationSteps > 0);
        assertEquals(7, finalPage.checkpoint().totals().files());
        assertEquals(12, finalPage.checkpoint().totals().bytes());
        assertEquals(3, finalPage.checkpoint().totals().directories());
        assertEquals(4, finalPage.checkpoint().totals().excluded());
        assertEquals(14, entries.size());
        assertEquals(14, entries.stream().map(ResumableNasInventoryReader.Entry::relativePath).distinct().count());
        assertTrue(entries.stream().anyMatch(entry -> entry.relativePath().equals("模型/楼层.osgb")));
        assertFalse(entries.stream().anyMatch(entry -> entry.relativePath().contains("should-not-be-traversed")));
    }

    @Test void unexitedNativeProcessesKeepBothExecutionSlotsAfterCallerTimeout() throws Exception {
        var root = root();
        var nativeExit = new CountDownLatch(1);
        var started = new CountDownLatch(2);
        var spawned = new AtomicInteger();
        PythonPinnedDirectoryPort.ProcessStarter starter = builder -> {
            spawned.incrementAndGet(); started.countDown();
            return new Process() {
                @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
                @Override public java.io.InputStream getInputStream() { return java.io.InputStream.nullInputStream(); }
                @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
                @Override public int waitFor() throws InterruptedException { nativeExit.await(); return 2; }
                @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException { return nativeExit.await(timeout, unit); }
                @Override public int exitValue() { if (isAlive()) throw new IllegalThreadStateException(); return 2; }
                @Override public boolean isAlive() { return nativeExit.getCount() > 0; }
                @Override public void destroy() { }
                @Override public Process destroyForcibly() { return this; }
            };
        };
        var port = new PythonPinnedDirectoryPort(new ObjectMapper(), helper(), hash(Files.readAllBytes(helper())),
            python(), hash(Files.readAllBytes(python())), Duration.ofMillis(400), () -> { }, starter, gate);
        try (var callers = Executors.newFixedThreadPool(2)) {
            try {
                var first = callers.submit(() -> assertThrows(ReadFailure.class, () -> port.read(root, "", List.of(), null, 1, 100)));
                var second = callers.submit(() -> assertThrows(ReadFailure.class, () -> port.read(root, "", List.of(), null, 1, 100)));
                assertTrue(started.await(2, TimeUnit.SECONDS));
                assertEquals(Failure.SOURCE_UNAVAILABLE, first.get(2, TimeUnit.SECONDS).reason());
                assertEquals(Failure.SOURCE_UNAVAILABLE, second.get(2, TimeUnit.SECONDS).reason());
                Thread.sleep(75);
                assertEquals(Failure.SOURCE_UNAVAILABLE, assertThrows(ReadFailure.class,
                    () -> port.read(root, "", List.of(), null, 1, 100)).reason());
                assertEquals(2, spawned.get(), "A kill request must not release a slot while the child is still alive");
            } finally { nativeExit.countDown(); }
        }
        long until = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (true) {
            try { adapter(helper(), Duration.ofSeconds(5)).read(root, "", List.of(), null, 1, 100); break; }
            catch (ReadFailure busy) { if (System.nanoTime() >= until) throw busy; Thread.sleep(10); }
        }
    }
}
