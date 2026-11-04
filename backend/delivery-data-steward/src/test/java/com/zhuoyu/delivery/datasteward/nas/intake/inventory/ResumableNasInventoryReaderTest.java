package com.zhuoyu.delivery.datasteward.nas.intake.inventory;

import static org.junit.jupiter.api.Assertions.*;
import static com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.*;
import static com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.*;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class ResumableNasInventoryReaderTest {
    static final Instant WHEN = Instant.parse("2026-11-02T00:00:00Z");
    static final AdmittedRoot ROOT = new AdmittedRoot("server-admission-1", Path.of("/isolated/authority"),
        Path.of("/isolated/authority/项目"), hash("authority"), hash("root"), "test-store", "test-type");
    static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception impossible) { throw new AssertionError(impossible); }
    }
    static Node file(String name, long size) { return new Node(name, Kind.FILE, size, WHEN, hash(name), true); }
    static Node dir(String name) { return new Node(name, Kind.DIRECTORY, 0, WHEN, hash(name), true); }
    static final class MemoryPort implements PinnedDirectoryPort {
        final Map<String,List<Node>> tree = new HashMap<>();
        final List<String> reads = new ArrayList<>();
        Failure failure;
        MemoryPort() { tree.put("", List.of()); }
        public DirectoryPage read(AdmittedRoot root, String relative, List<Ancestor> ancestors, String after, int limit, int maximum) throws IOException {
            reads.add(relative);
            if (failure != null) throw new ReadFailure(failure);
            var nodes = tree.get(relative);
            if (nodes == null) throw new ReadFailure(Failure.SOURCE_CHANGED);
            nodes = nodes.stream().sorted(Comparator.comparing(Node::name)).toList();
            var remaining = nodes.stream().filter(node -> after == null || node.name().compareTo(after) > 0).toList();
            String identity = relative.isEmpty() ? root.rootIdentity() : hash(Path.of(relative).getFileName().toString());
            return new DirectoryPage(root.authorityIdentity(), root.rootIdentity(), new DirectoryStamp(identity, WHEN),
                hash(nodes.stream().map(node -> node.name() + ":" + node.sizeBytes() + ":" + node.kind()).toList().toString()),
                nodes.size(), remaining.stream().limit(limit).toList(), remaining.size() <= limit);
        }
    }
    static Page finish(MemoryPort port, List<Entry> output, int pageSize) {
        var reader = new ResumableNasInventoryReader(port, Limits.defaults());
        var cursor = reader.begin(ROOT);
        for (int index = 0; index < 1000; index++) {
            var page = reader.next(ROOT, cursor, pageSize, () -> false);
            output.addAll(page.entries()); cursor = page.checkpoint();
            if (page.status() == Status.COMPLETE || page.status() == Status.INCOMPLETE) return page;
        }
        throw new AssertionError("did not finish");
    }
    @Test void excludesOnlyTheVerifiedRootDocumentAndKeepsForeignOrNestedNames() {
        var port=new MemoryPort();
        port.tree.put("",List.of(file("项目属性.json",40),dir("nested")));
        port.tree.put("nested",List.of(file("项目属性.json",40)));
        var raw=new ResumableNasInventoryReader(port,Limits.defaults());
        var reader=raw.excludingVerifiedSystemDocument(new Entry("项目属性.json",Kind.FILE,40,WHEN,hash("项目属性.json"),null));
        var page=reader.next(ROOT,reader.begin(ROOT),20,()->false);
        assertEquals(1,page.checkpoint().totals().files());
        assertEquals(1,page.checkpoint().totals().excluded());
        assertEquals("PROJECT_SYSTEM_DOCUMENT",page.entries().stream().filter(e->e.relativePath().equals("项目属性.json")).findFirst().orElseThrow().exclusionReason());
        assertNull(page.entries().stream().filter(e->e.relativePath().equals("nested/项目属性.json")).findFirst().orElseThrow().exclusionReason());
        assertEquals(2,raw.next(ROOT,raw.begin(ROOT),20,()->false).checkpoint().totals().files());
        var wrongIdentity=raw.excludingVerifiedSystemDocument(new Entry("项目属性.json",Kind.FILE,40,WHEN,hash("foreign"),null));
        assertEquals(2,wrongIdentity.next(ROOT,wrongIdentity.begin(ROOT),20,()->false).checkpoint().totals().files());
    }
    @Test void recursivelyIncludesUnknownExtensionsZeroBytesAndEmptyDirectoriesButKeepsExclusionReasons() {
        var port = new MemoryPort();
        port.tree.put("", List.of(file("设计.zzz", 5), file("README", 3), file("备份.bak", 7), file("业务.db", 9),
            file("零字节.bin", 0), dir("空目录"), dir("模型"), file(".DS_Store", 8), file("~$锁.docx", 2), dir("#recycle"),
            new Node("外部链接", Kind.SYMBOLIC_LINK, 0, WHEN, null, true)));
        port.tree.put("空目录", List.of()); port.tree.put("模型", List.of(file("楼层图.osgb", 12)));
        var entries = new ArrayList<Entry>(); var page = finish(port, entries, 2);
        assertEquals(Status.COMPLETE, page.status());
        assertEquals(6, page.checkpoint().totals().files()); assertEquals(36, page.checkpoint().totals().bytes());
        assertEquals(2, page.checkpoint().totals().directories()); assertEquals(4, page.checkpoint().totals().excluded());
        assertTrue(entries.stream().anyMatch(e -> e.relativePath().equals("空目录") && e.kind() == Kind.DIRECTORY));
        assertTrue(entries.stream().anyMatch(e -> e.relativePath().equals("模型/楼层图.osgb")));
        assertEquals("SYMBOLIC_LINK", entries.stream().filter(e -> e.relativePath().equals("外部链接")).findFirst().orElseThrow().exclusionReason());
        assertFalse(port.reads.contains("#recycle")); assertFalse(port.reads.contains("外部链接"));
    }
    @Test void firstTraversalIsNotCompleteAndSecondPassDetectsChangesInAnAlreadyFinishedChild() {
        var port = new MemoryPort(); port.tree.put("", List.of(dir("a"), file("z.txt", 1))); port.tree.put("a", List.of(file("inside", 1)));
        var reader = new ResumableNasInventoryReader(port, Limits.defaults()); var cursor = reader.begin(ROOT);
        Page page;
        do { page = reader.next(ROOT, cursor, 2, () -> false); cursor = page.checkpoint(); } while (page.status() == Status.MORE);
        assertEquals(Status.VERIFYING, page.status()); assertEquals(Pass.VERIFY, cursor.pass());
        port.tree.put("a", List.of(file("inside", 2)));
        do { page = reader.next(ROOT, cursor, 2, () -> false); cursor = page.checkpoint(); } while (page.status() == Status.VERIFYING);
        assertEquals(Status.INCOMPLETE, page.status()); assertEquals(Failure.DIRECTORY_CHANGED, page.failure());
    }
    @Test void aChangedDirectoryCannotResumeAnOldPageOrAdvanceItsCheckpoint() {
        var port = new MemoryPort(); port.tree.put("", List.of(file("a", 1), file("b", 1), file("c", 1)));
        var reader = new ResumableNasInventoryReader(port, Limits.defaults());
        var first = reader.next(ROOT, reader.begin(ROOT), 1, () -> false);
        port.tree.put("", List.of(file("a", 1), file("b", 2), file("c", 1)));
        var failed = reader.next(ROOT, first.checkpoint(), 1, () -> false);
        assertEquals(Status.INCOMPLETE, failed.status()); assertEquals(Failure.DIRECTORY_CHANGED, failed.failure());
        assertEquals(first.checkpoint(), failed.checkpoint()); assertTrue(failed.entries().isEmpty());
    }
    @Test void cancellationOrIoFailureNeverProducesACompletedScan() {
        var port = new MemoryPort(); var reader = new ResumableNasInventoryReader(port, Limits.defaults()); var cursor = reader.begin(ROOT);
        var cancelled = reader.next(ROOT, cursor, 10, () -> true);
        assertEquals(Failure.CANCELLED, cancelled.failure()); assertTrue(port.reads.isEmpty());
        port.failure = Failure.PINNING_UNSUPPORTED;
        var unsupported = reader.next(ROOT, cursor, 10, () -> false);
        assertEquals(Status.INCOMPLETE, unsupported.status()); assertEquals(Failure.PINNING_UNSUPPORTED, unsupported.failure());
    }
    @Test void aTruncatedTailCannotBecomeCompleteEvenIfItRepeatsAcrossBothPasses() {
        PinnedDirectoryPort truncated = (root, relative, ancestors, after, limit, maximum) ->
            new DirectoryPage(root.authorityIdentity(), root.rootIdentity(), new DirectoryStamp(root.rootIdentity(), WHEN),
                hash("three entries"), 3, after == null ? List.of(file("a", 1)) : List.of(), after != null);
        var reader = new ResumableNasInventoryReader(truncated, Limits.defaults());
        var page = reader.next(ROOT, reader.begin(ROOT), 1, () -> false);
        page = reader.next(ROOT, page.checkpoint(), 1, () -> false);
        assertEquals(Status.INCOMPLETE, page.status()); assertEquals(Failure.INVALID_PAGE, page.failure());
    }
    @Test void overflowingCheckpointCountersAreRejectedBeforeAnyIo() {
        var port = new MemoryPort(); var reader = new ResumableNasInventoryReader(port, Limits.defaults()); var valid = reader.begin(ROOT);
        var invalid = new Checkpoint(valid.rootBinding(), valid.pass(), valid.frontier(), valid.rollingDigest(), valid.enumeratedDigest(),
            new Totals(Long.MAX_VALUE, 0, 1, 0, 0));
        var page = reader.next(ROOT, invalid, 1, () -> false);
        assertEquals(Status.INCOMPLETE, page.status()); assertEquals(Failure.INVALID_CHECKPOINT, page.failure());
        assertTrue(port.reads.isEmpty());
    }
    @Test void privateCheckpointRoundTripsAndFreshReaderResumesWithoutDuplicatingFiles() {
        var port = new MemoryPort(); port.tree.put("", List.of(dir("中文子目录"), file("zero", 0)));
        port.tree.put("中文子目录", List.of(file("a".repeat(240) + ".自定义", 18), dir("empty"))); port.tree.put("中文子目录/empty", List.of());
        var reader = new ResumableNasInventoryReader(port, Limits.defaults()); var cursor = reader.begin(ROOT);
        var paths = new ArrayList<String>(); Page page = null;
        for (int i = 0; i < 50; i++) {
            reader = new ResumableNasInventoryReader(port, Limits.defaults());
            byte[] durable = InventoryCheckpointCodec.encode(cursor);
            assertTrue(durable.length < 5000);
            var restored = InventoryCheckpointCodec.decode(durable); assertEquals(cursor, restored);
            page = reader.next(ROOT, restored, i % 3 + 1, () -> false);
            page.entries().forEach(entry -> paths.add(entry.relativePath())); cursor = page.checkpoint();
            if (page.status() == Status.COMPLETE || page.status() == Status.INCOMPLETE) break;
        }
        assertEquals(Status.COMPLETE, page.status()); assertEquals(4, paths.size()); assertEquals(4, new HashSet<>(paths).size());
        assertEquals(2, page.checkpoint().totals().files()); assertEquals(18, page.checkpoint().totals().bytes());
    }
    @Test void checkpointCodecRejectsTruncationTrailingDataAndOversizedPayloads() {
        var reader = new ResumableNasInventoryReader(new MemoryPort(), Limits.defaults());
        byte[] valid = InventoryCheckpointCodec.encode(reader.begin(ROOT));
        assertThrows(IllegalArgumentException.class, () -> InventoryCheckpointCodec.decode(Arrays.copyOf(valid, valid.length - 1)));
        assertThrows(IllegalArgumentException.class, () -> InventoryCheckpointCodec.decode(Arrays.copyOf(valid, valid.length + 1)));
        assertThrows(IllegalArgumentException.class, () -> InventoryCheckpointCodec.decode(new byte[InventoryCheckpointCodec.MAX_BYTES + 1]));
    }
    @Test void aFrontierCannotPointAtADifferentChildThanItsParentCursor() {
        var port = new MemoryPort(); port.tree.put("", List.of(dir("a"), file("b", 1))); port.tree.put("a", List.of());
        var reader = new ResumableNasInventoryReader(port, Limits.defaults());
        var partial = reader.next(ROOT, reader.begin(ROOT), 1, () -> false).checkpoint();
        Frame parent = partial.frontier().getFirst();
        var invalid = new Checkpoint(partial.rootBinding(), partial.pass(), List.of(
            new Frame(parent.relativeDirectory(), parent.stamp(), parent.listingDigest(), parent.childCount(), parent.consumedChildren(), "b"),
            partial.frontier().getLast()), partial.rollingDigest(), partial.enumeratedDigest(), partial.totals());
        port.reads.clear(); var page = reader.next(ROOT, invalid, 1, () -> false);
        assertEquals(Failure.INVALID_CHECKPOINT, page.failure()); assertTrue(port.reads.isEmpty());
    }
    @Test void unicodeSupplementaryNamesKeepJavaOrderingAcrossPagesAndResume() {
        var port = new MemoryPort(); var names = List.of("Ａ.txt", "😀.bin", "中文.未知", "a.db");
        port.tree.put("", names.stream().map(name -> file(name, 0)).toList());
        var entries = new ArrayList<Entry>(); var page = finish(port, entries, 1);
        assertEquals(Status.COMPLETE, page.status());
        assertEquals(names.stream().sorted().toList(), entries.stream().map(Entry::relativePath).toList());
    }
    @Test void directoriesAreVisitedDepthFirstWithoutABreadthSizedFrontier() {
        var port = new MemoryPort(); var directories = new ArrayList<Node>();
        for (int i = 0; i < 200; i++) { String name = String.format("dir-%04d", i); directories.add(dir(name)); port.tree.put(name, List.of()); }
        port.tree.put("", directories);
        var reader = new ResumableNasInventoryReader(port, new Limits(20, 3, 8, 500)); var cursor = reader.begin(ROOT);
        Page page = null;
        for (int i = 0; i < 500; i++) {
            int beforeReads = port.reads.size(); page = reader.next(ROOT, cursor, 20, () -> false);
            assertTrue(port.reads.size() - beforeReads <= 3); assertTrue(page.checkpoint().frontier().size() <= 2);
            assertTrue(InventoryCheckpointCodec.encode(page.checkpoint()).length < 4000);
            cursor = page.checkpoint(); if (page.status() == Status.COMPLETE || page.status() == Status.INCOMPLETE) break;
        }
        assertEquals(Status.COMPLETE, page.status()); assertEquals(200, page.checkpoint().totals().directories());
    }
    @Test void depthDirectoryAndCrossStoreLimitsAreExplicitIncompleteResults() {
        var port = new MemoryPort(); port.tree.put("", List.of(dir("a"))); port.tree.put("a", List.of(dir("b"))); port.tree.put("a/b", List.of());
        var reader = new ResumableNasInventoryReader(port, new Limits(10, 10, 2, 100));
        assertEquals(Failure.DEPTH_LIMIT, reader.next(ROOT, reader.begin(ROOT), 10, () -> false).failure());
        reader = new ResumableNasInventoryReader(port, new Limits(10, 10, 10, 1)); port.tree.put("", List.of(file("a", 1), file("b", 1)));
        assertEquals(Failure.DIRECTORY_LIMIT, reader.next(ROOT, reader.begin(ROOT), 10, () -> false).failure());
        port.tree.put("", List.of(new Node("mount", Kind.DIRECTORY, 0, WHEN, hash("mount"), false)));
        assertEquals(Failure.CROSS_STORE, reader.next(ROOT, reader.begin(ROOT), 10, () -> false).failure());
    }
    @Test void sourceIdentityAndOutsideNamesAreRejectedBeforeReturningAnyEntries() {
        PinnedDirectoryPort wrongRoot = (root, path, ancestors, after, limit, maximum) ->
            new DirectoryPage(root.authorityIdentity(), hash("replaced"), new DirectoryStamp(root.rootIdentity(), WHEN), hash("empty"), 0, List.of(), true);
        var reader = new ResumableNasInventoryReader(wrongRoot, Limits.defaults());
        assertEquals(Failure.SOURCE_CHANGED, reader.next(ROOT, reader.begin(ROOT), 10, () -> false).failure());
        var port = new MemoryPort(); port.tree.put("", List.of(file("../outside", 1))); reader = new ResumableNasInventoryReader(port, Limits.defaults());
        assertEquals(Failure.INVALID_PAGE, reader.next(ROOT, reader.begin(ROOT), 10, () -> false).failure());
    }
    @Test void sameCheckpointCannotBeReusedForAnotherServerAdmission() {
        var port = new MemoryPort(); var reader = new ResumableNasInventoryReader(port, Limits.defaults()); var old = reader.begin(ROOT);
        var another = new AdmittedRoot("server-admission-2", ROOT.authority(), ROOT.root(), ROOT.authorityIdentity(), ROOT.rootIdentity(), ROOT.storeName(), ROOT.storeType());
        assertEquals(Failure.INVALID_CHECKPOINT, reader.next(another, old, 10, () -> false).failure()); assertTrue(port.reads.isEmpty());
    }
    @Test void persistedTotalsCannotChangeWithoutInvalidatingTheVerificationDigest() {
        var port = new MemoryPort(); port.tree.put("", List.of(file("a", 3))); var reader = new ResumableNasInventoryReader(port, Limits.defaults());
        var first = reader.next(ROOT, reader.begin(ROOT), 10, () -> false).checkpoint(); assertEquals(Pass.VERIFY, first.pass());
        var changed = new Checkpoint(first.rootBinding(), first.pass(), first.frontier(), first.rollingDigest(), first.enumeratedDigest(), new Totals(1, 4, 0, 0, 1));
        assertEquals(Status.INCOMPLETE, reader.next(ROOT, changed, 10, () -> false).status());
    }
    @Test void corruptCompleteCheckpointDoesNotReturnCompletionWithoutMatchingItsStoredDigest() {
        var port = new MemoryPort(); var reader = new ResumableNasInventoryReader(port, Limits.defaults()); var initial = reader.begin(ROOT);
        var invalid = new Checkpoint(initial.rootBinding(), Pass.COMPLETE, List.of(), hash("wrong"), hash("expected"), initial.totals());
        assertEquals(Failure.INVALID_CHECKPOINT, reader.next(ROOT, invalid, 10, () -> false).failure()); assertTrue(port.reads.isEmpty());
    }
    @Test void validationPassBindsTheCompleteDirectoryDigestEvenWhenVisibleNodeMetadataDidNotChange() {
        var changed = new java.util.concurrent.atomic.AtomicBoolean(false);
        PinnedDirectoryPort port = (root, path, ancestors, after, limit, maximum) -> new DirectoryPage(
            root.authorityIdentity(), root.rootIdentity(), new DirectoryStamp(root.rootIdentity(), WHEN),
            hash(changed.get() ? "ctime changed" : "initial full metadata"), 1, List.of(file("a", 3)), true);
        var reader = new ResumableNasInventoryReader(port, Limits.defaults());
        var first = reader.next(ROOT, reader.begin(ROOT), 10, () -> false); assertEquals(Status.VERIFYING, first.status());
        changed.set(true);
        assertEquals(Failure.DIRECTORY_CHANGED, reader.next(ROOT, first.checkpoint(), 10, () -> false).failure());
    }
}
