package com.zhuoyu.delivery.datasteward.storage;

final class StorageObjectificationFailureReclassificationPolicy {

    private final StorageObjectificationQueuePolicy queuePolicy =
        new StorageObjectificationQueuePolicy();

    Decision classify(Evidence evidence) {
        if (evidence == null) {
            return governance("EVIDENCE_MISSING", "缺少可复核证据。", "重新巡检后再处理。");
        }
        StorageObjectificationQueuePolicy.FailureDecision base =
            queuePolicy.classify(evidence.failureCode());
        if (evidence.globalPaused()) {
            return decision(
                "GLOBAL_DEPENDENCY", "GLOBAL_PAUSED", false,
                "全局对象化依赖当前未就绪。", "恢复全局依赖后重新执行 dry-run。");
        }
        if ("GLOBAL_PAUSED".equals(base.retryDisposition())) {
            return decision(
                base.failureCategory(), "GLOBAL_PAUSED", false,
                "失败码指向全局依赖异常。", "恢复全局依赖后重新执行 dry-run。");
        }
        if (evidence.projectCircuitOpen()
            || "PROJECT_CIRCUIT_OPEN".equals(base.retryDisposition())) {
            return decision(
                "PROJECT_CIRCUIT", "PROJECT_CIRCUIT_OPEN", false,
                "当前项目的对象化链路已熔断。", "排查项目级连续失败并由管理员解除熔断。");
        }
        if (evidence.objectRepairRequired()
            || "OBJECT_REPAIR_REQUIRED".equals(base.retryDisposition())) {
            return decision(
                "OBJECT_INTEGRITY", "OBJECT_REPAIR_REQUIRED", false,
                "已登记对象缺失、不可读或校验不一致。", "进入对象修复流程，不得静默回退 NAS。");
        }
        if (!evidence.sameProject()
            || !evidence.lifecycleActive()
            || !evidence.uniqueActiveBinding()) {
            return governance(
                "LEDGER_CONFLICT",
                "项目、生命周期或来源绑定存在冲突。",
                "由项目管理员核对台账与业务引用。");
        }
        if (!evidence.sourceReadable()) {
            return governance(
                "SOURCE_UNREADABLE",
                "NAS 来源当前缺失或不可读。",
                "确认来源位置或标记为独立治理项。");
        }
        if (!evidence.sizeMatches()
            || !evidence.mtimeMatches()
            || !evidence.stableObservation()
            || !evidence.snapshotMatches()) {
            return decision(
                "SOURCE_CHANGED", "WAIT_SOURCE_STABILITY", false,
                "来源快照仍在变化或已过期。",
                "等待完整递归巡检连续两次观察稳定。");
        }
        if (!evidence.fullShaMatches() && !evidence.checksumBootstrapEligible()) {
            return governance(
                "CHECKSUM_CONFLICT",
                "来源缺少完整 SHA-256，或当前内容与证据不一致。",
                "重新计算完整 SHA-256 并排除业务冲突。");
        }
        if (evidence.checksumBootstrapEligible()) {
            return decision(
                "CHECKSUM_BOOTSTRAP", "RECLASSIFY_AND_RETRY", true,
                "来源快照稳定，但尚未持久化完整 SHA-256。",
                "由对象化 Worker 在上传时计算并复核来源与对象 SHA-256。");
        }

        return switch (base.retryDisposition()) {
            case "AUTO_RETRY" -> decision(
                base.failureCategory(), "AUTO_RETRY", true,
                "来源证据稳定，历史失败属于可恢复的对象存储异常。",
                "按现有持久化队列执行有限次数重试。");
            case "RECLASSIFY_AND_RETRY", "WAIT_SOURCE_STABILITY" -> decision(
                base.failureCategory(), "RECLASSIFY_AND_RETRY", true,
                "历史失败已通过当前来源快照复核。",
                "写入正式失败码后使用现有队列幂等重试。");
            case "OBJECT_REPAIR_REQUIRED" -> decision(
                base.failureCategory(), "OBJECT_REPAIR_REQUIRED", false,
                "失败码指向对象完整性问题。",
                "进入对象修复流程，不得静默回退 NAS。");
            case "PROJECT_CIRCUIT_OPEN" -> decision(
                base.failureCategory(), "PROJECT_CIRCUIT_OPEN", false,
                "失败码指向项目级熔断。",
                "排查项目级连续失败并由管理员解除熔断。");
            case "GLOBAL_PAUSED" -> decision(
                base.failureCategory(), "GLOBAL_PAUSED", false,
                "失败码指向全局依赖异常。",
                "恢复全局依赖后重新执行 dry-run。");
            default -> governance(
                base.failureCategory(),
                "失败原因需要人工治理，不能安全自动重试。",
                "由项目管理员按建议动作处理。");
        };
    }

    private Decision governance(String category, String reason, String suggestedAction) {
        return decision(category, "GOVERNANCE_REQUIRED", false, reason, suggestedAction);
    }

    private Decision decision(
        String category,
        String disposition,
        boolean retryEligible,
        String reason,
        String suggestedAction
    ) {
        return new Decision(category, disposition, retryEligible, reason, suggestedAction);
    }

    record Evidence(
        String failureCode,
        boolean globalPaused,
        boolean projectCircuitOpen,
        boolean objectRepairRequired,
        boolean sameProject,
        boolean lifecycleActive,
        boolean uniqueActiveBinding,
        boolean sourceReadable,
        boolean sizeMatches,
        boolean mtimeMatches,
        boolean stableObservation,
        boolean snapshotMatches,
        boolean checksumBootstrapEligible,
        boolean fullShaMatches
    ) {
    }

    record Decision(
        String failureCategory,
        String disposition,
        boolean retryEligible,
        String reason,
        String suggestedAction
    ) {
    }
}
