package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryCommand;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort.ExplicitRetryResult;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionDecision;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.function.ToLongFunction;
import org.springframework.http.HttpStatus;

/** An employee can return one finished local job to its original queue after the previous worker has released it. */
final class BimLwMacExplicitRetry {
    private final LongPredicate projectScope;
    private final BimLwMacManualRoute route;
    private final BimLwMacSingleClaimCoordinator.Slots slots;
    private final BimLwV2RetryAdmissionPort admission;
    private final Function<BimLwV2RetryAdmissionPort, BimLwV2ExplicitRetryPort> repository;

    BimLwMacExplicitRetry(long projectId, BimLwMacManualRoute route, BimLwMacSingleClaimCoordinator.Slots slots,
                          BimLwV2RetryAdmissionPort admission, Function<BimLwV2RetryAdmissionPort, BimLwV2ExplicitRetryPort> repository) {
        this(id -> id == projectId, route, slots, admission, repository);
    }

    BimLwMacExplicitRetry(LongPredicate projectScope, BimLwMacManualRoute route, BimLwMacSingleClaimCoordinator.Slots slots,
                          BimLwV2RetryAdmissionPort admission, Function<BimLwV2RetryAdmissionPort, BimLwV2ExplicitRetryPort> repository) {
        this.projectScope = projectScope;
        this.route = route;
        this.slots = slots;
        this.admission = admission;
        this.repository = repository;
    }

    boolean canRetry(long userId, ExplicitRetryCommand command) {
        return projectScope.test(command.projectId()) && route.retryIdentity(userId, command, false).isPresent();
    }

    record Outcome(ExplicitRetryResult result, long jobId) { }

    Outcome requeue(long userId, ExplicitRetryCommand command, ToLongFunction<Runnable> submitSuccessor) {
        if (!projectScope.test(command.projectId())) return new Outcome(ExplicitRetryResult.NOT_ADMITTED, command.jobId());
        var selected = route.retryIdentity(userId, command, false);
        if (selected.isEmpty()) return new Outcome(ExplicitRetryResult.NOT_RETRYABLE, command.jobId());
        // Never change a terminal row while an earlier attempt or crash recovery still needs it to prove cleanup.
        try (var slot = slots.tryAcquire(selected.get().identity()).orElseThrow(() -> new BusinessException(
                "BIM_LW_MAC_RETRY_BUSY", "转换节点正在处理或清理任务，请稍后重试", HttpStatus.CONFLICT))) {
            slot.assertOwned();
            if (selected.get().targetChanged()) {
                long nextJob = submitSuccessor.applyAsLong(() -> {
                    slot.assertOwned();
                    if (!selected.equals(route.retryIdentity(userId, command, true))) {
                        throw new BusinessException("BIM_LW_RETRY_NOT_AVAILABLE", "原任务或转换配置已变化，请刷新后重试", HttpStatus.CONFLICT);
                    }
                });
                if (nextJob <= 0 || nextJob == command.jobId()) {
                    throw new IllegalStateException("Changed Mac conversion target must create a separate generation");
                }
                return new Outcome(ExplicitRetryResult.REQUEUED, nextJob);
            }
            var result = repository.apply((target, fence) -> {
                slot.assertOwned();
                if (target.jobId() != command.jobId() || target.targetGeneration() != selected.get().identity().targetGeneration()
                    || !selected.equals(route.retryIdentity(userId, command, true))) {
                    return AdmissionSnapshot.rejected(AdmissionDecision.SCOPE_MISMATCH);
                }
                return admission.lockAndEvaluate(target, fence);
            }).requeue(command);
            return new Outcome(result, command.jobId());
        } catch (BimLwMacHostAuthority.WarmingUp warmingUp) {
            throw new BusinessException("BIM_LW_MAC_WORKER_WARMING_UP",
                "转换服务正在准备，请在两分钟后重新打开模型并重试。", HttpStatus.CONFLICT);
        }
    }
}
