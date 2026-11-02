package com.zhuoyu.delivery.datasteward.nas.intake.inventory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/** Internal I/O boundary; never accept these private values from an HTTP request.
 * Implementations open every component relative to a pinned directory descriptor with no-follow,
 * verify the admitted authority/root and ancestor identities before and after observing the page,
 * and never enumerate through a symlink. Unsupported pinning must fail closed, without a path-based fallback.
 */
public interface PinnedDirectoryPort {
    /** Scan one directory, retaining at most limit lexicographically smallest names after afterName.
     * The listing digest covers ALL immediate children and their no-follow metadata, even on a short page.
     * It must be independent of iteration order and include names, kinds, identities, sizes and timestamps.
     * maxChildren bounds scan work; timeout/cancellation and process-output limits belong to this I/O adapter.
     * Return INCOMPLETE through ReadFailure on identity/listing change, unreadability or resource limits.
     */
    DirectoryPage read(AdmittedRoot root, String relativeDirectory, List<Ancestor> ancestors,
                       String afterName, int limit, int maxChildren) throws IOException;

    record AdmittedRoot(String admissionId, Path authority, Path root, String authorityIdentity,
                        String rootIdentity, String storeName, String storeType) {
        @Override public String toString() { return "AdmittedRoot[private]"; }
    }
    record DirectoryStamp(String identity, Instant modifiedAt) {
        @Override public String toString() { return "DirectoryStamp[private]"; }
    }
    record Ancestor(String relativeDirectory, DirectoryStamp stamp) {
        @Override public String toString() { return "Ancestor[private]"; }
    }
    enum Kind { FILE, DIRECTORY, SYMBOLIC_LINK, SPECIAL }
    record Node(String name, Kind kind, long sizeBytes, Instant modifiedAt,
                String identity, boolean sameStore) {
        @Override public String toString() { return "Node[kind=" + kind + "]"; }
    }
    record DirectoryPage(String authorityIdentity, String rootIdentity, DirectoryStamp stamp,
                         String listingDigest, long childCount, List<Node> entries, boolean exhausted) {
        public DirectoryPage { entries = List.copyOf(entries); }
        @Override public String toString() { return "DirectoryPage[count=" + entries.size() + ", exhausted=" + exhausted + "]"; }
    }
    enum Failure {
        SOURCE_CHANGED, SOURCE_UNAVAILABLE, DIRECTORY_CHANGED, PINNING_UNSUPPORTED,
        CROSS_STORE, DIRECTORY_LIMIT, DEPTH_LIMIT, INVALID_PAGE, INVALID_CHECKPOINT, CANCELLED, COUNTER_OVERFLOW
    }
    final class ReadFailure extends IOException {
        private final Failure reason;
        public ReadFailure(Failure reason) { super(reason.name()); this.reason = reason; }
        public Failure reason() { return reason; }
    }
}
