package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort.ClaimRequest;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort.ClaimedAttempt;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class BimLwV2WorkerLoopTest {

    @Test
    void recoversExpiredAttemptsBeforeClaimingPendingWork() {
        List<String> events = new ArrayList<>();
        BimLwV2ExpiredAttemptRecoveryPort recovery = limit -> {
            events.add("recover-" + limit);
            return 1;
        };
        BimLwV2AttemptClaimPort claims = request -> {
            events.add("claim");
            return List.of();
        };
        BimLwV2AttemptExecutionService executions = mock(
            BimLwV2AttemptExecutionService.class
        );
        var loop = new BimLwV2WorkerLoop(
            recovery,
            claims,
            executions,
            request(2),
            Path.of("build", "bim-lw-attempts")
        );

        loop.tick();

        assertThat(events).containsExactly("recover-2", "claim");
    }

    @Test
    void neverClaimsNewWorkWhenExpiredAttemptRecoveryFailsClosed() {
        BimLwV2ExpiredAttemptRecoveryPort recovery = limit -> {
            throw new IllegalStateException("recovery unavailable");
        };
        BimLwV2AttemptClaimPort claims = mock(BimLwV2AttemptClaimPort.class);
        BimLwV2AttemptExecutionService executions = mock(
            BimLwV2AttemptExecutionService.class
        );
        var loop = new BimLwV2WorkerLoop(
            recovery,
            claims,
            executions,
            request(1),
            Path.of("build", "bim-lw-attempts")
        );

        assertThatThrownBy(loop::tick)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("recovery unavailable");

        verify(claims, org.mockito.Mockito.never()).claimPending(any());
    }

    @Test
    void skipsAnOverlappingTickWithoutClaimingMoreWork() throws Exception {
        BimLwV2AttemptClaimPort claims = mock(BimLwV2AttemptClaimPort.class);
        BimLwV2AttemptExecutionService executions = mock(
            BimLwV2AttemptExecutionService.class
        );
        when(claims.claimPending(request(1))).thenReturn(List.of(
            claimed(81L, 71L, "f".repeat(64), "worker-a")
        ));
        CountDownLatch executing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(executions.execute(any())).thenAnswer(invocation -> {
            executing.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test release timed out");
            }
            return new BimLwV2AttemptExecutionService.ExecutionResult(81L, 71L);
        });
        var loop = new BimLwV2WorkerLoop(
            claims,
            executions,
            request(1),
            Path.of("build", "bim-lw-attempts")
        );
        try (var executor = Executors.newSingleThreadExecutor()) {
            var activeTick = executor.submit(loop::tick);
            assertThat(executing.await(5, TimeUnit.SECONDS)).isTrue();

            assertThat(loop.tick()).isEqualTo(
                new BimLwV2WorkerLoop.TickResult(0, 0, 0, true)
            );

            release.countDown();
            assertThat(activeTick.get(5, TimeUnit.SECONDS).succeeded()).isEqualTo(1);
        }
        verify(claims).claimPending(request(1));
    }

    @Test
    void claimsTheNextAttemptOnlyAfterThePreviousExecutionReturns() {
        List<String> events = new ArrayList<>();
        List<ClaimedAttempt> queue = new ArrayList<>(List.of(
            claimed(81L, 71L, "f".repeat(64), "worker-a"),
            claimed(82L, 72L, "e".repeat(64), "worker-b")
        ));
        BimLwV2AttemptClaimPort claims = request -> {
            events.add("claim");
            return queue.isEmpty() ? List.of() : List.of(queue.removeFirst());
        };
        BimLwV2AttemptExecutionService executions = mock(
            BimLwV2AttemptExecutionService.class
        );
        when(executions.execute(any())).thenAnswer(invocation -> {
            BimLwV2AttemptExecutionService.Command command = invocation.getArgument(0);
            events.add("execute-" + command.claim().attemptId());
            return new BimLwV2AttemptExecutionService.ExecutionResult(
                command.claim().attemptId(),
                command.claim().jobId()
            );
        });
        var loop = new BimLwV2WorkerLoop(
            claims,
            executions,
            request(2),
            Path.of("build", "bim-lw-attempts")
        );

        loop.tick();

        assertThat(events).containsExactly(
            "claim", "execute-81", "claim", "execute-82"
        );
    }

    @Test
    void executesEveryClaimedAttemptUnderAnIsolatedAttemptRoot() {
        BimLwV2AttemptClaimPort claims = mock(BimLwV2AttemptClaimPort.class);
        BimLwV2AttemptExecutionService executions = mock(
            BimLwV2AttemptExecutionService.class
        );
        ClaimRequest request = request(2);
        when(claims.claimPending(request(1))).thenReturn(
            List.of(claimed(81L, 71L, "f".repeat(64), "worker-a")),
            List.of(claimed(82L, 72L, "e".repeat(64), "worker-b"))
        );
        when(executions.execute(any())).thenAnswer(invocation -> {
            BimLwV2AttemptExecutionService.Command command = invocation.getArgument(0);
            return new BimLwV2AttemptExecutionService.ExecutionResult(
                command.claim().attemptId(),
                command.claim().jobId()
            );
        });
        Path root = Path.of("build", "bim-lw-attempts");
        var loop = new BimLwV2WorkerLoop(claims, executions, request, root);

        var result = loop.tick();

        assertThat(result).isEqualTo(
            new BimLwV2WorkerLoop.TickResult(2, 2, 0, false)
        );
        var command = ArgumentCaptor.forClass(
            BimLwV2AttemptExecutionService.Command.class
        );
        verify(executions, org.mockito.Mockito.times(2)).execute(command.capture());
        assertThat(command.getAllValues())
            .extracting(BimLwV2AttemptExecutionService.Command::newAttemptRoot)
            .containsExactly(
                root.toAbsolutePath().normalize()
                    .resolve("attempt-71-81"),
                root.toAbsolutePath().normalize()
                    .resolve("attempt-72-82")
            );
    }

    private static ClaimedAttempt claimed(
        long attemptId,
        long jobId,
        String fence,
        String owner
    ) {
        return new ClaimedAttempt(
            new BimLwV2AttemptClaim(attemptId, jobId, 1L, fence),
            owner,
            300
        );
    }

    private static ClaimRequest request(int maxJobs) {
        return new ClaimRequest(
            maxJobs,
            "IFC_OPEN_SOURCE",
            "worker-build-1",
            "converter-1",
            "sha256:pinned-provider-image",
            "a".repeat(64),
            "bim-worker",
            300
        );
    }
}
