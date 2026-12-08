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

    private static PendingWork work(long project, long cohortVersion) {
        return new PendingWork(new ExactPendingIdentity(1, project, 2, 3, 4, 5, 6, 7, "version", "b".repeat(64), 8, 1),
            new AdmissionFence(9, cohortVersion, 0, 0, 10, 0));
    }
}
