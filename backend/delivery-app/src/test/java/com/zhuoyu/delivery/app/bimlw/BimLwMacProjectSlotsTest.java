package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLwMacProjectSlotsTest {
    @TempDir Path temp;
    Path root;
    long uid;
    BimLwMacExecutionOwnership.ControlPin pin;
    BimLwMacHostAuthority host;

    @BeforeEach void install() throws Exception {
        root = Files.createDirectory(temp.toRealPath().resolve("slot"),
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path lock = Files.createFile(root.resolve("executor.lock"),
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        uid = stat(root, "uid");
        pin = new BimLwMacExecutionOwnership.ControlPin(stat(root, "dev"), stat(root, "ino"),
            stat(lock, "dev"), stat(lock, "ino"));
        Instant now = Instant.parse("2026-11-21T01:00:00Z");
        var id = new BimLwMacHostAuthority.Identity("11111111-1111-1111-1111-111111111111", 501,
            "c".repeat(64), "d".repeat(64));
        host = new BimLwMacHostAuthority(Clock.fixed(now, ZoneOffset.UTC), id, () -> id,
            () -> new BimLwMacHostAuthority.Observation(id, now.minusSeconds(120), now, true));
    }

    @Test void consecutiveModelsReuseTheSameLockAndNeverOverlap() {
        var first = source(31);
        var second = source(32);
        var slots = slots((p, guard) -> { throw new AssertionError("completed claim should leave no recovery work"); });
        var cmd = command(first);
        var claim = new BimLwV2AttemptClaim(14, first.jobId(), 2, cmd.fencingToken());
        try (var handle = slots.tryAcquire(first).orElseThrow()) {
            handle.markClaimUncertain(first, cmd);
            handle.recordClaimed(claim);
            assertThat(slots.tryAcquire(second)).isEmpty();
            assertThatThrownBy(() -> handle.confirmClean(new BimLwV2AttemptClaim(15, first.jobId(), 3, "other")))
                .isInstanceOf(IllegalStateException.class);
            handle.confirmClean(claim);
            assertThat(slots.tryAcquire(second)).isEmpty();
        }
        try (var next = slots.tryAcquire(second).orElseThrow()) {
            next.markClaimUncertain(second, command(second));
            next.confirmNoClaim(second);
        }
        try (var third = slots.tryAcquire(source(33)).orElseThrow()) { third.assertOwned(); }
    }

    @Test void interruptedClaimBlocksNewWorkUntilThePriorFenceIsReconciled() {
        var first = source(31);
        var second = source(32);
        try (var handle = slots((p, guard) -> false).tryAcquire(first).orElseThrow()) {
            handle.markClaimUncertain(first, command(first));
        }
        var observed = new AtomicReference<BimLwMacProjectSlots.Pending>();
        var replacement = slots((pending, guard) -> { observed.set(pending); return false; });
        assertThat(replacement.tryAcquire(second)).isEmpty();
        assertThat(observed.get()).isEqualTo(BimLwMacProjectSlots.Pending.from(first, command(first)));
        assertThat(observed.get().fenceHash()).isNotEqualTo(command(first).fencingToken());
        var reconciled = slots((pending, guard) -> pending.equals(observed.get()));
        try (var handle = reconciled.tryAcquire(second).orElseThrow()) {
            handle.markClaimUncertain(second, command(second));
            assertThatThrownBy(() -> handle.recordClaimed(new BimLwV2AttemptClaim(2, second.jobId(), 1, "wrong")))
                .isInstanceOf(IllegalStateException.class);
            handle.confirmNoClaim(second);
        }
    }

    @Test void brokenOrChangedClaimDoesNotBecomeAnIdleSlot() throws Exception {
        var first = source(31);
        var slots = slots((p, guard) -> { throw new AssertionError("invalid marker must not be reconciled"); });
        try (var handle = slots.tryAcquire(first).orElseThrow()) {
            handle.markClaimUncertain(first, command(first));
            Files.writeString(root.resolve("project-claim.pending"), "partial");
            assertThatThrownBy(handle::assertOwned).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> handle.confirmNoClaim(first)).isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> slots.tryAcquire(source(32))).isInstanceOf(IllegalStateException.class);
    }

    @Test void differentPhysicalVersionOrTargetHasDifferentSelectionIdentity() {
        var initial = source(31);
        var revised = new ExactPendingIdentity(initial.jobId(), initial.projectId(), initial.modelId(),
            initial.fileId(), initial.revisionId(), initial.revisionObjectId(), initial.objectVersionId(),
            initial.storageObjectId(), "changed-object-version", initial.sourceChecksum(), initial.sourceSizeBytes(), 2);
        assertThat(BimLwMacProjectSlots.selectionHash(initial)).isNotEqualTo(BimLwMacProjectSlots.selectionHash(revised));
    }

    private BimLwMacProjectSlots slots(BimLwMacProjectSlots.Recovery recovery) {
        return new BimLwMacProjectSlots(root, uid, pin, host, recovery);
    }

    private static ExactPendingIdentity source(long job) {
        return new ExactPendingIdentity(job, 7, job + 10, job + 20, 12, 15, 16, 18, "physical:" + job,
            "a".repeat(64), job * 1024, 1);
    }

    private static StartAttemptCommand command(ExactPendingIdentity source) {
        return new StartAttemptCommand(source.jobId(), "local-mac", "worker", "converter", "provider", "cfg",
            "lease-" + source.jobId(), "mac", 90);
    }

    private static long stat(Path path, String key) throws Exception {
        return ((Number) Files.getAttribute(path, "unix:" + key)).longValue();
    }
}
