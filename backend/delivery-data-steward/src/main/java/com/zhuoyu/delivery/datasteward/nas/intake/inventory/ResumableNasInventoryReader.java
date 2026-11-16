package com.zhuoyu.delivery.datasteward.nas.intake.inventory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
import static com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.*;

/** A private, side-effect-free inventory step. The caller commits entries and next checkpoint atomically. */
public final class ResumableNasInventoryReader {
    private final PinnedDirectoryPort port;
    private final Limits limits;
    private Entry verifiedSystemDocument;
    public ResumableNasInventoryReader(PinnedDirectoryPort port, Limits limits) {
        this.port = Objects.requireNonNull(port); this.limits = Objects.requireNonNull(limits);
        if (limits.maxPageEntries < 1 || limits.maxPageEntries > 500 || limits.maxDirectoryReads < 1 || limits.maxDirectoryReads > 128
            || limits.maxDepth < 1 || limits.maxDepth > 256 || limits.maxDirectoryChildren < 1 || limits.maxDirectoryChildren > 1_000_000) {
            throw new IllegalArgumentException("Invalid inventory limits");
        }
    }
    /** Per-quantum capability supplied only after the worker verifies the frozen project document. */
    public ResumableNasInventoryReader excludingVerifiedSystemDocument(Entry expected) {
        if(expected==null || !"项目属性.json".equals(expected.relativePath()) || expected.kind()!=Kind.FILE
            || !hex(expected.identity()) || expected.sizeBytes()<1 || expected.sizeBytes()>16384)
            throw new IllegalArgumentException("Invalid verified system document");
        var copy=new ResumableNasInventoryReader(port,limits);copy.verifiedSystemDocument=expected;return copy;
    }
    public record Limits(int maxPageEntries, int maxDirectoryReads, int maxDepth, int maxDirectoryChildren) {
        public static Limits defaults() { return new Limits(500, 64, 128, 100_000); }
    }
    public enum Pass { ENUMERATE, VERIFY, COMPLETE }
    public enum Status { MORE, VERIFYING, COMPLETE, INCOMPLETE }
    public record Totals(long files, long bytes, long directories, long excluded, long observedEntries) {}
    public record Frame(String relativeDirectory, DirectoryStamp stamp, String listingDigest, long childCount, long consumedChildren, String afterName) {
        @Override public String toString() { return "Frame[private]"; }
    }
    public record Checkpoint(String rootBinding, Pass pass, List<Frame> frontier, String rollingDigest,
                             String enumeratedDigest, Totals totals) {
        public Checkpoint { frontier = List.copyOf(frontier); }
        @Override public String toString() { return "Checkpoint[pass=" + pass + ", depth=" + frontier.size() + "]"; }
    }
    public record Entry(String relativePath, Kind kind, long sizeBytes, Instant modifiedAt, String identity, String exclusionReason) {
        @Override public String toString() { return "Entry[kind=" + kind + ", excluded=" + exclusionReason + "]"; }
    }
    public record Page(List<Entry> entries, Checkpoint checkpoint, Status status, Failure failure) {
        public Page { entries = List.copyOf(entries); }
    }
    public Checkpoint begin(AdmittedRoot root) {
        validateRoot(root);
        return new Checkpoint(binding(root), Pass.ENUMERATE, List.of(emptyRoot()), seed(root), null, new Totals(0, 0, 0, 0, 0));
    }
    public Page next(AdmittedRoot root, Checkpoint checkpoint, int limit, BooleanSupplier cancelled) {
        validateRoot(root); Objects.requireNonNull(cancelled);
        if (limit < 1 || limit > limits.maxPageEntries) throw new IllegalArgumentException("Invalid inventory page size");
        try { validateCheckpoint(root, checkpoint, limits.maxDepth); }
        catch (IllegalArgumentException | ArithmeticException invalid) { return failed(checkpoint, Failure.INVALID_CHECKPOINT); }
        if (checkpoint.pass == Pass.COMPLETE) return new Page(List.of(), checkpoint, Status.COMPLETE, null);
        var frontier = new ArrayList<>(checkpoint.frontier);
        var output = new ArrayList<Entry>();
        String digest = checkpoint.rollingDigest;
        Totals totals = checkpoint.totals;
        int work = 0, reads = 0;
        try {
            while (!frontier.isEmpty() && work < limit && reads < limits.maxDirectoryReads) {
                notCancelled(cancelled);
                int index = frontier.size() - 1;
                Frame frame = frontier.get(index);
                List<Ancestor> ancestors = frontier.subList(0, index).stream()
                    .map(parent -> new Ancestor(parent.relativeDirectory, parent.stamp)).toList();
                DirectoryPage page = port.read(root, frame.relativeDirectory, ancestors, frame.afterName,
                    limit - work, limits.maxDirectoryChildren);
                reads++;
                notCancelled(cancelled);
                validatePage(root, frame, page, limit - work);
                if (frame.listingDigest == null) {
                    digest = append(digest, "DIRECTORY_SNAPSHOT", frame.relativeDirectory, page.stamp().identity(),
                        page.stamp().modifiedAt().toString(), page.listingDigest(), Long.toString(page.childCount()));
                    frame = new Frame(frame.relativeDirectory, page.stamp(), page.listingDigest(), page.childCount(), frame.consumedChildren, frame.afterName);
                    frontier.set(index, frame);
                }
                if (page.entries().isEmpty()) {
                    if (frame.consumedChildren != page.childCount()) throw new ReadFailure(Failure.INVALID_PAGE);
                    frontier.removeLast(); work++; continue;
                }
                boolean descended = false;
                for (Node node : page.entries()) {
                    notCancelled(cancelled);
                    if (!node.sameStore() && node.kind() != Kind.SYMBOLIC_LINK) throw new ReadFailure(Failure.CROSS_STORE);
                    String reason = exclusion(node);
                    String relative = frame.relativeDirectory.isEmpty() ? node.name() : frame.relativeDirectory + "/" + node.name();
                    if(reason==null && verifiedSystemDocument!=null && relative.equals(verifiedSystemDocument.relativePath())
                        && node.kind()==Kind.FILE && node.identity().equals(verifiedSystemDocument.identity())
                        && node.sizeBytes()==verifiedSystemDocument.sizeBytes())reason="PROJECT_SYSTEM_DOCUMENT";
                    Entry entry = new Entry(relative, node.kind(), node.kind() == Kind.FILE ? node.sizeBytes() : 0,
                        node.modifiedAt(), node.identity(), reason);
                    digest = append(digest, entry.relativePath, entry.kind.name(), Long.toString(entry.sizeBytes),
                        entry.modifiedAt.toString(), Objects.toString(entry.identity, ""), Objects.toString(reason, ""));
                    if (checkpoint.pass == Pass.ENUMERATE) { output.add(entry); totals = add(totals, entry); }
                    work++;
                    frame = new Frame(frame.relativeDirectory, frame.stamp, frame.listingDigest, frame.childCount, Math.addExact(frame.consumedChildren, 1), node.name());
                    frontier.set(index, frame);
                    if (node.kind() == Kind.DIRECTORY && reason == null) {
                        if (frontier.size() >= limits.maxDepth) throw new ReadFailure(Failure.DEPTH_LIMIT);
                        frontier.add(new Frame(relative, new DirectoryStamp(node.identity(), node.modifiedAt()), null, -1, 0, null));
                        descended = true;
                        break;
                    }
                }
                if (page.exhausted() && !descended) {
                    if (frame.consumedChildren != page.childCount()) throw new ReadFailure(Failure.INVALID_PAGE);
                    frontier.removeLast();
                }
            }
            if (frontier.isEmpty()) {
                if (checkpoint.pass == Pass.ENUMERATE) {
                    var next = new Checkpoint(checkpoint.rootBinding, Pass.VERIFY, List.of(emptyRoot()), seed(root), finishDigest(digest, totals), totals);
                    return new Page(output, next, Status.VERIFYING, null);
                }
                digest = finishDigest(digest, totals);
                if (!digest.equals(checkpoint.enumeratedDigest)) throw new ReadFailure(Failure.DIRECTORY_CHANGED);
                var next = new Checkpoint(checkpoint.rootBinding, Pass.COMPLETE, List.of(), digest, checkpoint.enumeratedDigest, totals);
                return new Page(List.of(), next, Status.COMPLETE, null);
            }
            var next = new Checkpoint(checkpoint.rootBinding, checkpoint.pass, frontier, digest, checkpoint.enumeratedDigest, totals);
            return new Page(output, next, checkpoint.pass == Pass.VERIFY ? Status.VERIFYING : Status.MORE, null);
        } catch (ReadFailure failure) {
            return failed(checkpoint, failure.reason());
        } catch (IOException | SecurityException failure) {
            return failed(checkpoint, Failure.SOURCE_UNAVAILABLE);
        } catch (ArithmeticException overflow) {
            return failed(checkpoint, Failure.COUNTER_OVERFLOW);
        }
    }

    private static Page failed(Checkpoint checkpoint, Failure failure) { return new Page(List.of(), checkpoint, Status.INCOMPLETE, failure); }
    private static Frame emptyRoot() { return new Frame("", null, null, -1, 0, null); }
    private static void notCancelled(BooleanSupplier cancelled) throws ReadFailure {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new ReadFailure(Failure.CANCELLED);
    }
    private static Totals add(Totals before, Entry entry) {
        boolean accepted = entry.exclusionReason == null;
        return new Totals(Math.addExact(before.files, accepted && entry.kind == Kind.FILE ? 1 : 0),
            Math.addExact(before.bytes, accepted && entry.kind == Kind.FILE ? entry.sizeBytes : 0),
            Math.addExact(before.directories, accepted && entry.kind == Kind.DIRECTORY ? 1 : 0),
            Math.addExact(before.excluded, accepted ? 0 : 1), Math.addExact(before.observedEntries, 1));
    }
    // Same deliberate exclusions as cdc81ab5 NasBusinessFileDomain. No extension allowlist.
    private static String exclusion(Node node) {
        if (node.kind() == Kind.SYMBOLIC_LINK) return "SYMBOLIC_LINK";
        if (node.kind() == Kind.SPECIAL) return "SPECIAL_FILE";
        if (node.kind() == Kind.DIRECTORY && Set.of("#recycle", ".snapshot", "@eaDir", ".delivery-quarantine").contains(node.name())) return "SYSTEM_DIRECTORY";
        if (node.kind() == Kind.FILE && (node.name().equals(".DS_Store") || node.name().equalsIgnoreCase("thumbs.db") || node.name().startsWith("~$"))) return "SYSTEM_METADATA_OR_LOCK";
        if (node.name().indexOf('\\') >= 0 || node.name().chars().anyMatch(Character::isISOControl)) return "UNSUPPORTED_NAME";
        return null;
    }
    private void validatePage(AdmittedRoot root, Frame frame, DirectoryPage page, int limit) throws ReadFailure {
        if (page == null || !root.authorityIdentity().equals(page.authorityIdentity()) || !root.rootIdentity().equals(page.rootIdentity())) throw new ReadFailure(Failure.SOURCE_CHANGED);
        if (!validStamp(page.stamp()) || !hex(page.listingDigest()) || page.childCount() < 0 || page.entries().size() > limit
            || frame.consumedChildren > page.childCount() || page.entries().size() > page.childCount() - frame.consumedChildren
            || !page.exhausted() && page.entries().isEmpty()
            || frame.afterName == null && page.exhausted() && page.childCount() != page.entries().size()) throw new ReadFailure(Failure.INVALID_PAGE);
        if (page.childCount() > limits.maxDirectoryChildren) throw new ReadFailure(Failure.DIRECTORY_LIMIT);
        if (frame.stamp != null && !frame.stamp.equals(page.stamp()) || frame.listingDigest != null
            && (!frame.listingDigest.equals(page.listingDigest()) || frame.childCount != page.childCount())) throw new ReadFailure(Failure.DIRECTORY_CHANGED);
        String previous = frame.afterName;
        for (Node node : page.entries()) {
            if (node == null || !validName(node.name()) || node.kind() == null || node.sizeBytes() < 0 || node.modifiedAt() == null
                || previous != null && node.name().compareTo(previous) <= 0
                || (node.kind() == Kind.FILE || node.kind() == Kind.DIRECTORY) && !hex(node.identity())) throw new ReadFailure(Failure.INVALID_PAGE);
            previous = node.name();
        }
    }
    private static void validateRoot(AdmittedRoot root) {
        if (root == null || root.admissionId() == null || root.admissionId().isBlank() || root.admissionId().length() > 256
            || root.authority() == null || root.root() == null || !root.authority().isAbsolute() || !root.root().isAbsolute()
            || !root.authority().equals(root.authority().normalize()) || !root.root().equals(root.root().normalize())
            || !root.authority().equals(root.root().getParent()) || !hex(root.authorityIdentity()) || !hex(root.rootIdentity())
            || root.storeName() == null || root.storeName().isBlank() || root.storeType() == null || root.storeType().isBlank()) {
            throw new IllegalArgumentException("Server-admitted root required");
        }
    }
    private static void validateCheckpoint(AdmittedRoot root, Checkpoint checkpoint, int maxDepth) {
        if (checkpoint == null || !binding(root).equals(checkpoint.rootBinding) || checkpoint.pass == null || !hex(checkpoint.rollingDigest)
            || checkpoint.totals == null || checkpoint.frontier.size() > maxDepth
            || checkpoint.pass == Pass.COMPLETE != checkpoint.frontier.isEmpty()
            || checkpoint.pass == Pass.COMPLETE && !checkpoint.rollingDigest.equals(checkpoint.enumeratedDigest)
            || checkpoint.pass != Pass.ENUMERATE && !hex(checkpoint.enumeratedDigest)
            || checkpoint.pass == Pass.ENUMERATE && checkpoint.enumeratedDigest != null) throw new IllegalArgumentException("Invalid private checkpoint");
        var t = checkpoint.totals;
        if (t.files < 0 || t.bytes < 0 || t.directories < 0 || t.excluded < 0 || t.observedEntries < 0
            || Math.addExact(Math.addExact(t.files, t.directories), t.excluded) != t.observedEntries) throw new IllegalArgumentException("Invalid counters");
        String previous = null; Frame previousFrame = null;
        for (Frame frame : checkpoint.frontier) {
            if (frame == null || !validRelative(frame.relativeDirectory) || previous == null && !frame.relativeDirectory.isEmpty()
                || previous != null && !Objects.equals(Path.of(frame.relativeDirectory).getParent() == null ? "" : Path.of(frame.relativeDirectory).getParent().toString(), previous)
                || previousFrame != null && (previousFrame.stamp == null || previousFrame.listingDigest == null
                    || !Objects.equals(previousFrame.afterName, Path.of(frame.relativeDirectory).getFileName().toString()))
                || frame.stamp != null && !validStamp(frame.stamp) || frame.listingDigest != null && (!hex(frame.listingDigest) || frame.stamp == null || frame.childCount < 0)
                || frame.consumedChildren < 0 || frame.listingDigest != null && frame.consumedChildren > frame.childCount
                || frame.listingDigest == null && (frame.childCount != -1 || frame.consumedChildren != 0 || frame.afterName != null)
                || (frame.afterName == null) != (frame.consumedChildren == 0)
                || frame.afterName != null && !validName(frame.afterName)) throw new IllegalArgumentException("Invalid private frontier");
            previous = frame.relativeDirectory; previousFrame = frame;
        }
    }
    static boolean hex(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    static boolean validName(String name) { return name != null && !name.isEmpty() && name.length() <= 4096 && !name.equals(".") && !name.equals("..") && name.indexOf('/') < 0 && name.indexOf('\0') < 0; }
    private static boolean validRelative(String relative) {
        if (relative == null || relative.length() > 32768 || relative.indexOf('\\') >= 0 || relative.chars().anyMatch(Character::isISOControl)) return false;
        try { return !Path.of(relative).isAbsolute() && Path.of(relative).normalize().toString().equals(relative)
            && Arrays.stream(relative.split("/")).noneMatch(part -> part.equals(".") || part.equals("..")); }
        catch (RuntimeException invalid) { return false; }
    }
    private static boolean validStamp(DirectoryStamp stamp) { return stamp != null && hex(stamp.identity()) && stamp.modifiedAt() != null; }
    private static String seed(AdmittedRoot root) { return append("", "nas-intake-inventory-v1", binding(root)); }
    private static String finishDigest(String digest, Totals totals) { return append(digest, "TOTALS", Long.toString(totals.files),
        Long.toString(totals.bytes), Long.toString(totals.directories), Long.toString(totals.excluded), Long.toString(totals.observedEntries)); }
    public static void verifyHistorical(AdmittedRoot root, Checkpoint checkpoint) {
        validateRoot(root);
        validateCheckpoint(root,checkpoint,256); // The persisted codec permits up to 256 frames.
    }

    private static String binding(AdmittedRoot root) { return append("", root.admissionId(), root.authority().toString(), root.root().toString(),
        root.authorityIdentity(), root.rootIdentity(), root.storeName(), root.storeType()); }
    private static String append(String previous, String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(previous.getBytes(StandardCharsets.US_ASCII));
            for (String part : parts) { byte[] bytes = part.getBytes(StandardCharsets.UTF_8); digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array()); digest.update(bytes); }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
