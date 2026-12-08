package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.*;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.*;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BimLwMacExplicitRetryTest {
    private static final String SHA = "c".repeat(64);
    private static final ExplicitRetryCommand CMD = new ExplicitRetryCommand(5, 844, 12, 13, 14, 15, 16, 17, SHA, 1244);
    private static final ExactPendingIdentity ID = new ExactPendingIdentity(5, 844, 12, 13, 14, 15, 16, 17, "etag:abc", SHA, 1244, 1);
    private static final BimLwMacManualRoute.Target TARGET = new BimLwMacManualRoute.Target("sha256:" + SHA, "mac", SHA, 2, 1, SHA);
    private final BimLwMacManualRoute route = mock(BimLwMacManualRoute.class);
    private final BimLwMacSingleClaimCoordinator.Slots slots = mock(BimLwMacSingleClaimCoordinator.Slots.class);
    private final BimLwMacSingleClaimCoordinator.Slot slot = mock(BimLwMacSingleClaimCoordinator.Slot.class);
    private final BimLwV2RetryAdmissionPort admission = mock(BimLwV2RetryAdmissionPort.class);
    private final AtomicBoolean ordinaryCas = new AtomicBoolean();
    private final BimLwMacExplicitRetry retry = new BimLwMacExplicitRetry(844, route, slots, admission, check -> cmd -> {
        var target = new RetryTarget(cmd.jobId(), 1, cmd.projectId(), cmd.modelId(), cmd.fileId(), cmd.revisionId(),
            cmd.sourceRevisionObjectId(), cmd.sourceObjectVersionId(), "BIM_VIEW", "v3", TARGET.workerBuildId(), "mac", SHA);
        var grant = check.lockAndEvaluate(target);
        if (grant.decision() != AdmissionDecision.ADMITTED) return ExplicitRetryResult.NOT_ADMITTED;
        ordinaryCas.set(true);
        return ExplicitRetryResult.REQUEUED;
    });

    private void select(boolean changed) {
        var chosen = new BimLwMacManualRoute.RetrySelection(ID, TARGET, changed);
        when(route.retryIdentity(7,CMD,false)).thenReturn(Optional.of(chosen));
        when(route.retryIdentity(7,CMD,true)).thenReturn(Optional.of(chosen));
        when(slots.tryAcquire(ID)).thenReturn(Optional.of(slot));
        when(admission.lockAndEvaluate(any(), isNull())).thenReturn(new AdmissionSnapshot(AdmissionDecision.ADMITTED,
            new AdmissionFence(2,1,0,0,8,0)));
    }

    @Test void unchangedTargetUsesTheOriginalJobAndTheExistingCompareAndSet() {
        select(false);
        assertThat(retry.requeue(7,CMD, guard -> { throw new AssertionError(); })).isEqualTo(
            new BimLwMacExplicitRetry.Outcome(ExplicitRetryResult.REQUEUED, 5));
        assertThat(ordinaryCas).isTrue();
        verify(slot).close();
        verify(slot,never()).markClaimUncertain(any());
    }

    @Test void changedTargetCreatesANewGenerationOnlyAfterTheOriginalAndSourceAreLockedAgain() {
        select(true);
        assertThat(retry.requeue(7,CMD, guard -> { guard.run(); return 6; })).isEqualTo(
            new BimLwMacExplicitRetry.Outcome(ExplicitRetryResult.REQUEUED, 6));
        assertThat(ordinaryCas).isFalse();
        verify(route).retryIdentity(7,CMD,true);
        verify(slot).close();
        verifyNoInteractions(admission);
    }

    @Test void concurrentReplacementCannotCreateOrRedirectTheSuccessor() {
        select(true);
        when(route.retryIdentity(7,CMD,true)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> retry.requeue(7,CMD, guard -> { guard.run(); throw new AssertionError(); }))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_RETRY_NOT_AVAILABLE");
        verify(slot).close();
        assertThat(ordinaryCas).isFalse();
    }

    @Test void revokedAdmissionCannotRequeueTheOldJob() {
        select(false);
        when(route.retryIdentity(7,CMD,true)).thenReturn(Optional.empty());
        assertThat(retry.requeue(7,CMD, guard -> { throw new AssertionError(); }).result()).isEqualTo(ExplicitRetryResult.NOT_ADMITTED);
        assertThat(ordinaryCas).isFalse();
        verify(slot).close();
    }

    @Test void aLiveAttemptOrUnconfirmedCleanupNeverReachesTheWriteTransaction() {
        select(true);
        when(slots.tryAcquire(ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> retry.requeue(7,CMD, guard -> { throw new AssertionError(); }))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_MAC_RETRY_BUSY");
        verify(route, never()).retryIdentity(7,CMD,true);
        verifyNoInteractions(admission);
    }

    @Test void healthyWorkerStillCollectingSamplesReturnsARecoverableConflict() {
        select(false);
        var now = java.time.Instant.parse("2026-11-22T02:00:00Z");
        var id = new BimLwMacHostAuthority.Identity("11111111-1111-1111-1111-111111111111", 501, SHA, SHA);
        var host = new BimLwMacHostAuthority(java.time.Clock.fixed(now, java.time.ZoneOffset.UTC), id, () -> id,
            () -> new BimLwMacHostAuthority.Observation(id, now.minusSeconds(119), now, true));
        when(slots.tryAcquire(ID)).thenAnswer(i -> { host.requireAdmission(); return Optional.of(slot); });

        assertThatThrownBy(() -> retry.requeue(7, CMD, guard -> { throw new AssertionError(); }))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_MAC_WORKER_WARMING_UP");
        verify(route, never()).retryIdentity(7, CMD, true);
        verifyNoInteractions(admission);
    }

    @Test void unhealthyOrStaleObservationsAndIdentityFailuresKeepTheirOriginalErrors() {
        select(false);
        var now = java.time.Instant.parse("2026-11-22T02:00:00Z");
        var id = new BimLwMacHostAuthority.Identity("11111111-1111-1111-1111-111111111111", 501, SHA, SHA);
        var changed = new BimLwMacHostAuthority.Identity(id.bootSessionId(), 502, SHA, SHA);
        var clock = java.time.Clock.fixed(now, java.time.ZoneOffset.UTC);
        var healthy = new BimLwMacHostAuthority.Observation(id, now.minusSeconds(30), now, true);
        var stale = new BimLwMacHostAuthority.Observation(id, now.minusSeconds(30), now.minusSeconds(6), true);
        var unhealthy = new BimLwMacHostAuthority.Observation(id, now.minusSeconds(30), now, false);
        for (var host : java.util.List.of(new BimLwMacHostAuthority(clock, id, () -> id, () -> stale),
                new BimLwMacHostAuthority(clock, id, () -> id, () -> unhealthy),
                new BimLwMacHostAuthority(clock, id, () -> changed, () -> healthy))) {
            doAnswer(i -> { host.requireAdmission(); return Optional.of(slot); }).when(slots).tryAcquire(ID);
            assertThatThrownBy(() -> retry.requeue(7, CMD, guard -> { throw new AssertionError(); }))
                .isExactlyInstanceOf(IllegalStateException.class);
        }
        verifyNoInteractions(admission);
    }

    @Test void anotherProjectCannotAcquireTheMacLock() {
        var other = new ExplicitRetryCommand(5, 843, 12, 13, 14, 15, 16, 17, SHA, 1244);
        assertThat(retry.canRetry(7,other)).isFalse();
        assertThat(retry.requeue(7,other, guard -> { throw new AssertionError(); }).result()).isEqualTo(ExplicitRetryResult.NOT_ADMITTED);
        verifyNoInteractions(route,slots,admission);
    }
}
