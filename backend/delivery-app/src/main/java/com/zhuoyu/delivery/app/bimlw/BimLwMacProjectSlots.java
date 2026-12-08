package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One OS lock for the Mac; an unfinished SQL claim survives a process or host restart. */
final class BimLwMacProjectSlots implements BimLwMacSingleClaimCoordinator.Slots {
    private static final String MARKER = "project-claim.pending";
    private static final int MAX_MARKER_BYTES = 224;
    private static final Pattern RECORD = Pattern.compile(
        "MAC_IFC_SLOT_1 ([1-9][0-9]{0,18}) ([1-9][0-9]{0,18}) ([0-9a-f]{64}) ([0-9a-f]{64})\n");

    record Pending(long projectId, long jobId, String selectionHash, String fenceHash) {
        static Pending from(ExactPendingIdentity source, StartAttemptCommand command) {
            if (command.jobId() != source.jobId() || command.fencingToken() == null
                || command.fencingToken().isBlank()) {
                throw new IllegalArgumentException("Mac slot requires the intended SQL claim");
            }
            return new Pending(source.projectId(), source.jobId(), BimLwMacProjectSlots.selectionHash(source),
                sha256(command.fencingToken()));
        }

        byte[] bytes() {
            return ("MAC_IFC_SLOT_1 " + projectId + " " + jobId + " " + selectionHash + " " + fenceHash + "\n")
                .getBytes(StandardCharsets.US_ASCII);
        }

        static Pending read(byte[] bytes) throws IOException {
            Matcher match = RECORD.matcher(new String(bytes, StandardCharsets.US_ASCII));
            if (!match.matches()) throw new IOException("Mac claim marker is incomplete");
            try {
                return new Pending(Long.parseLong(match.group(1)), Long.parseLong(match.group(2)),
                    match.group(3), match.group(4));
            } catch (NumberFormatException e) {
                throw new IOException("Mac claim marker identifiers are invalid", e);
            }
        }
    }

    @FunctionalInterface
    interface Recovery {
        /** Return true only after reconciling this exact claim with durable DB and local cleanup evidence. */
        boolean isSafeToRelease(Pending pending, BimLwV2AttemptOwnershipProbe guard);
    }

    private final Path root;
    private final long uid;
    private final BimLwMacExecutionOwnership.ControlPin control;
    private final BimLwMacHostAuthority host;
    private final Recovery recovery;

    BimLwMacProjectSlots(Path root, long uid, BimLwMacExecutionOwnership.ControlPin control,
                         BimLwMacHostAuthority host, Recovery recovery) {
        this.root = Objects.requireNonNull(root);
        this.uid = uid;
        this.control = Objects.requireNonNull(control);
        this.host = Objects.requireNonNull(host);
        this.recovery = Objects.requireNonNull(recovery);
    }

    @Override
    public Optional<BimLwMacSingleClaimCoordinator.Slot> tryAcquire(ExactPendingIdentity identity) {
        Objects.requireNonNull(identity);
        host.requireAdmission();
        var owner = new BimLwMacExecutionOwnership(root, uid, control);
        var slot = new Handle(owner, identity);
        boolean handedOff = false;
        try {
            if (!owner.tryAcquire()) return Optional.empty();
            slot.expected = readPending();
            slot.assertOwned();
            if (slot.expected != null) {
                if (!recovery.isSafeToRelease(slot.expected, slot::assertOwned)) return Optional.empty();
                slot.clear();
            }
            handedOff = true;
            return Optional.of(slot);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot open the Mac conversion slot", e);
        } finally {
            if (!handedOff) slot.close();
        }
    }

    static String selectionHash(ExactPendingIdentity source) {
        return sha256(String.join(":", "MAC_IFC_SELECTION_V1", Long.toString(source.projectId()),
            Long.toString(source.jobId()), Long.toString(source.modelId()), Long.toString(source.fileId()),
            Long.toString(source.revisionId()), Long.toString(source.revisionObjectId()),
            Long.toString(source.objectVersionId()), Long.toString(source.storageObjectId()),
            sha256(source.physicalObjectVersionId()), source.sourceChecksum(), Long.toString(source.sourceSizeBytes()),
            Long.toString(source.targetGeneration())));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Missing SHA-256", e);
        }
    }

    private Pending readPending() throws IOException {
        Path marker = root.resolve(MARKER);
        try {
            var attributes = Files.readAttributes(marker, "unix:dev,mode,uid,nlink,size", LinkOption.NOFOLLOW_LINKS);
            if (((Number) attributes.get("dev")).longValue() != control.rootDevice()
                || ((Number) attributes.get("uid")).longValue() != uid
                || ((Number) attributes.get("mode")).intValue() != 0100600
                || ((Number) attributes.get("nlink")).longValue() != 1
                || ((Number) attributes.get("size")).longValue() > MAX_MARKER_BYTES) {
                throw new IOException("Invalid Mac claim marker");
            }
        } catch (NoSuchFileException absent) {
            return null;
        }
        try (var file = Files.newInputStream(marker, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return Pending.read(file.readNBytes(MAX_MARKER_BYTES + 1));
        }
    }

    private void syncRoot() throws IOException {
        try (var directory = FileChannel.open(root, StandardOpenOption.READ)) {
            directory.force(true);
        }
    }

    private final class Handle implements BimLwMacSingleClaimCoordinator.Slot {
        private final BimLwMacExecutionOwnership owner;
        private final ExactPendingIdentity identity;
        private Pending expected;
        private BimLwV2AttemptClaim claimed;
        private boolean terminal;
        private boolean closed;

        Handle(BimLwMacExecutionOwnership owner, ExactPendingIdentity identity) {
            this.owner = owner;
            this.identity = identity;
        }

        @Override public synchronized void assertOwned() {
            host.requireSameHost();
            try {
                if (closed || !owner.isOwned() || !Objects.equals(expected, readPending())) {
                    throw new IOException("Mac conversion ownership changed");
                }
            } catch (IOException e) {
                throw new IllegalStateException("Cannot verify the active Mac conversion slot", e);
            }
        }

        @Override public void markClaimUncertain(ExactPendingIdentity identity) {
            throw new IllegalStateException("The reusable Mac slot requires the SQL claim fencing token");
        }

        @Override public synchronized void markClaimUncertain(ExactPendingIdentity selection, StartAttemptCommand command) {
            assertOwned();
            host.requireAdmission();
            if (!identity.equals(selection) || expected != null || claimed != null || terminal) {
                throw new IllegalStateException("Mac conversion slot already used or selection changed");
            }
            var pending = Pending.from(identity, command);
            try {
                var temporary = Files.createTempFile(root, ".claim-", ".tmp",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                try {
                    try (var file = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                        ByteBuffer bytes = ByteBuffer.wrap(pending.bytes());
                        while (bytes.hasRemaining()) file.write(bytes);
                        file.force(true);
                    }
                    assertOwned();
                    Files.move(temporary, root.resolve(MARKER), StandardCopyOption.ATOMIC_MOVE);
                    syncRoot();
                } finally {
                    Files.deleteIfExists(temporary);
                }
                expected = pending;
                assertOwned();
            } catch (IOException e) {
                throw new IllegalStateException("Cannot persist the proposed Mac claim", e);
            }
        }

        @Override public synchronized void recordClaimed(BimLwV2AttemptClaim claim) {
            assertOwned();
            if (expected == null || claimed != null || !matchesClaim(claim)) {
                throw new IllegalStateException("Mac SQL claim differs from its durable intent");
            }
            claimed = claim;
        }

        @Override public synchronized void confirmNoClaim(ExactPendingIdentity selection) {
            if (!identity.equals(selection) || expected == null || claimed != null) {
                throw new IllegalStateException("Cannot release an unconfirmed Mac claim");
            }
            clear();
            terminal = true;
        }

        @Override public synchronized void confirmClean(BimLwV2AttemptClaim claim) {
            if (claimed == null || !claimed.equals(claim) || !matchesClaim(claim)) {
                throw new IllegalStateException("Mac cleanup refers to another attempt");
            }
            clear();
            terminal = true;
        }

        private boolean matchesClaim(BimLwV2AttemptClaim claim) {
            return expected != null && claim != null && claim.jobId() == expected.jobId()
                && claim.attemptId() > 0 && claim.leaseEpoch() > 0 && claim.fencingToken() != null
                && expected.fenceHash().equals(sha256(claim.fencingToken()));
        }

        private void clear() {
            assertOwned();
            try {
                Files.delete(root.resolve(MARKER));
                syncRoot();
                expected = null;
            } catch (IOException e) {
                throw new IllegalStateException("Cannot clear the completed Mac claim", e);
            }
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            try {
                owner.close();
            } catch (IOException e) {
                throw new IllegalStateException("Cannot release the Mac conversion lock", e);
            }
        }
    }
}
