package com.zhuoyu.delivery.datasteward.maintenance;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(name = "delivery.file-maintenance.enabled", havingValue = "true")
public class FileMaintenanceControlService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FileMaintenanceControlService.class);
    public record Command(@NotBlank String runId, @NotBlank String buildSha256, @Positive long expectedVersion) { }
    public record RecoveryBlocker(String code, String message) { }
    public record Status(String runId, String buildSha256, FileWorkGate.Snapshot work,
                         RecoveryBlocker recoveryBlocker) { }
    private final FileMaintenanceRuntime runtime;
    private final SystemRoleApplicationService roles;
    private final AuthorizationMutationLockService authorization;
    private final AuditLogApplicationService audit;
    private final TransactionTemplate transaction;

    public FileMaintenanceControlService(FileMaintenanceRuntime runtime, SystemRoleApplicationService roles,
        AuthorizationMutationLockService authorization, AuditLogApplicationService audit,
        PlatformTransactionManager transactions) {
        this.runtime = runtime;
        this.roles = roles;
        this.authorization = authorization;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Status status(long actorId) { roles.requireSuperAdmin(actorId); return current(); }

    public synchronized Status drain(long actorId, Command command) {
        roles.requireSuperAdmin(actorId);
        requireCurrent(command);
        boolean[] changed = {false};
        try {
            transaction.executeWithoutResult(status -> {
                authorization.lockSuperAdminMutex();
                authorization.lockUsersForSuperAdminMutation(List.of(actorId));
                roles.requireSuperAdmin(actorId);
                requireCurrent(command);
                var result = runtime.gate().drain();
                changed[0] = true;
                // Closing is safe before audit; opening below requires a committed intent first.
                audit.record(null, "data-steward", "file.maintenance.intent", "FILE_MAINTENANCE",
                    runtime.runId(), actorId, Map.of("action", "DRAIN", "expectedVersion", command.expectedVersion(),
                        "buildSha256", runtime.buildSha256()));
                audit.record(null, "data-steward", "file.maintenance.result", "FILE_MAINTENANCE",
                    runtime.runId(), actorId, Map.of("action", "DRAIN", "mode", result.mode().name(),
                        "rowVersion", result.rowVersion()));
            });
        } catch (RuntimeException failure) {
            if (!changed[0]) throw failure;
            logAuditFailure(actorId, "DRAIN");
            throw auditUnavailable();
        }
        return current();
    }
    public synchronized Status resume(long actorId, Command command) { return resumeAuthorized(actorId, command); }

    private Status resumeAuthorized(long actorId, Command command) {
        roles.requireSuperAdmin(actorId);
        requireCurrent(command);
        String action = "RESUME";
        transaction.executeWithoutResult(status -> {
            authorization.lockSuperAdminMutex();
            authorization.lockUsersForSuperAdminMutation(List.of(actorId));
            roles.requireSuperAdmin(actorId);
            requireCurrent(command);
            audit.record(null, "data-steward", "file.maintenance.intent", "FILE_MAINTENANCE",
                runtime.runId(), actorId, Map.of("action", action, "expectedVersion", command.expectedVersion(),
                    "buildSha256", runtime.buildSha256()));
        });
        boolean[] changed = {false};
        try {
            transaction.executeWithoutResult(status -> {
                authorization.lockSuperAdminMutex();
                authorization.lockUsersForSuperAdminMutation(List.of(actorId));
                roles.requireSuperAdmin(actorId);
                requireCurrent(command);
                FileWorkGate.Snapshot result = runtime.gate().resume(command.expectedVersion());
                changed[0] = true;
                audit.record(null, "data-steward", "file.maintenance.result", "FILE_MAINTENANCE",
                    runtime.runId(), actorId,
                    Map.of("action", action, "mode", result.mode().name(), "rowVersion", result.rowVersion()));
            });
        } catch (RuntimeException failure) {
            if (!changed[0]) throw failure;
            runtime.gate().drain();
            logAuditFailure(actorId, action);
            throw auditUnavailable();
        }
        return current();
    }

    private void requireCurrent(Command command) {
        if (command == null || !runtime.runId().equals(command.runId())
            || !runtime.buildSha256().equals(command.buildSha256())
            || runtime.gate().snapshot().rowVersion() != command.expectedVersion()) {
            throw new BusinessException("FILE_MAINTENANCE_CONTROL_CONFLICT",
                "维护状态已变化，请刷新后重试。", HttpStatus.CONFLICT);
        }
    }

    private Status current() {
        var work = runtime.gate().snapshot();
        RecoveryBlocker blocker = work.mode() == FileWorkGate.Mode.RECOVERY_REQUIRED
            ? new RecoveryBlocker("FILE_MAINTENANCE_OUTCOME_UNPROVEN",
                "上次运行或当前执行的文件操作结果尚未核实，文件处理保持关闭。当前任务数为零不代表已安全完成；需要核对持久操作记录后恢复，不能删除状态文件或直接重新开启。")
            : null;
        return new Status(runtime.runId(), runtime.buildSha256(), work, blocker);
    }

    private static BusinessException auditUnavailable() {
        return new BusinessException("FILE_MAINTENANCE_AUDIT_UNAVAILABLE",
            "维护审计暂不可用，文件处理保持关闭，请联系管理员。", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private void logAuditFailure(long actorId, String action) {
        var state = runtime.gate().snapshot();
        log.error("File maintenance audit unavailable action={} actor={} run={} version={} mode={}",
            action, actorId, runtime.runId(), state.rowVersion(), state.mode());
    }
}
