package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacPendingWorkRepository.PendingWork;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacPendingWorkRepository.Scope;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BimLwMacScopedConsumerTest {
    private static final Scope SCOPE = new Scope(41, "a".repeat(64), 721, "sha256:" + "b".repeat(64),
        "ifc-mac", "c".repeat(64));
    private static final Path ROOT = Path.of("/private/isolated/attempts");

    @Test void aForeignProjectOrCohortNeverReachesTheHostOrClaim() {
        var selected = new AtomicReference<PendingWork>();
        var claims = new AtomicInteger();
        var host = new AtomicInteger();
        var consumer = new BimLwMacScopedConsumer(SCOPE, "provider", "test-lease", 60, ROOT,
            () -> Optional.ofNullable(selected.get()), host::incrementAndGet, (work, command, root) -> claims.incrementAndGet());
        consumer.runOnce();
        selected.set(work(42, 721));
        assertThatThrownBy(consumer::runOnce).isInstanceOf(IllegalStateException.class);
        selected.set(work(41, 722));
        assertThatThrownBy(consumer::runOnce).isInstanceOf(IllegalStateException.class);
        assertThat(claims.get()).isZero();
        assertThat(host.get()).isZero();
    }

    @Test void overlappingTickDoesNotClaimAndEachSerialAttemptGetsANewFence() {
        var holder = new AtomicReference<BimLwMacScopedConsumer>();
        var targets = new ArrayList<StartAttemptCommand>();
        var selected = work(41, 721);
        holder.set(new BimLwMacScopedConsumer(SCOPE, "provider", "test-lease", 60, ROOT, () -> Optional.of(selected),
            () -> {}, (work, command, root) -> {
                assertThat(work).isSameAs(selected);
                assertThat(root).isEqualTo(ROOT);
                assertThat(command.authenticatedNodeHandle()).isNull();
                assertThat(command.leaseOwner()).isEqualTo("test-lease");
                assertThat(command.jobId()).isEqualTo(selected.identity().jobId());
                assertThat(command.fencingToken()).matches("[0-9a-f]{64}");
                targets.add(command);
                holder.get().runOnce();
            }));
        holder.get().runOnce();
        holder.get().runOnce();
        assertThat(targets).hasSize(2);
        assertThat(targets.get(0).fencingToken()).isNotEqualTo(targets.get(1).fencingToken());
    }

    @Test void anAuditedPoolConsumesTwoProjectsSeriallyIncludingTheFirstReleaseCallback() {
        var pool = new Scope(41, SCOPE.cohortKey(), SCOPE.cohortVersion(), SCOPE.workerBuildId(),
            SCOPE.converterVersion(), SCOPE.configDigest(), true);
        var holder = new AtomicReference<BimLwMacScopedConsumer>();
        var selected = new AtomicReference<>(work(41, 721));
        var seen = new ArrayList<String>();
        holder.set(new BimLwMacScopedConsumer(pool, "provider", "test-lease", 60, ROOT,
            () -> Optional.of(selected.get()), () -> {}, (job, cmd, root) -> {
                long project = job.identity().projectId();
                seen.add("claim-" + project);
                if (project == 41) {
                    selected.set(work(42, 721));
                    holder.get().runOnce();
                }
                seen.add("release-" + project);
            }));
        holder.get().runOnce();
        holder.get().runOnce();
        assertThat(seen).containsExactly("claim-41", "release-41", "claim-42", "release-42");
    }

    @Test void generalPoolAcceptsNewProjectsAndRejectsAnotherCohortBeforeHostAdmission() {
        var pool = new Scope(0, SCOPE.cohortKey(), SCOPE.cohortVersion(), SCOPE.workerBuildId(),
            SCOPE.converterVersion(), SCOPE.configDigest(), true);
        var selected = new AtomicReference<>(work(971, 722));
        var seen = new ArrayList<Long>();
        var host = new AtomicInteger();
        var consumer = new BimLwMacScopedConsumer(pool, "provider", "test-lease", 60, ROOT, () -> Optional.of(selected.get()),
            host::incrementAndGet, (job, cmd, root) -> seen.add(job.identity().projectId()));
        assertThatThrownBy(consumer::runOnce).isInstanceOf(IllegalStateException.class);
        assertThat(host.get()).isZero();
        selected.set(work(971, 721));
        consumer.runOnce();
        selected.set(work(972, 721));
        consumer.runOnce();
        assertThat(seen).containsExactly(971L, 972L);
    }

    private static PendingWork work(long project, long cohortVersion) {
        return new PendingWork(new ExactPendingIdentity(1, project, 2, 3, 4, 5, 6, 7, "version", "b".repeat(64), 8, 1),
            new AdmissionFence(9, cohortVersion, 0, 0, 10, 0));
    }
}
