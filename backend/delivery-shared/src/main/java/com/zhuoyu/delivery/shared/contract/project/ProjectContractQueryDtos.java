package com.zhuoyu.delivery.shared.contract.project;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class ProjectContractQueryDtos {

    public static final String CONTRACT_VERSION = "PROJECT_CONTRACT_QUERY_V1";

    private ProjectContractQueryDtos() {
    }

    public enum ProjectContractAction {
        VIEW,
        MANAGE
    }

    public record ProjectContractStage(
        Integer stageNo,
        String stageName,
        BigDecimal plannedPercent,
        BigDecimal receivedPercent,
        BigDecimal plannedAmount,
        BigDecimal receivedAmount,
        BigDecimal outstandingAmount,
        Long rowVersion
    ) {
    }

    public record ProjectContractLegacySummary(
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        Boolean requiresAllocation
    ) {
    }

    public record ProjectContractProfile(
        String contractVersion,
        Long projectId,
        String projectCode,
        String projectName,
        String contractClientName,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal outstandingAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        Integer paymentReminderLeadDays,
        String businessRemark,
        List<ProjectContractStage> stages,
        Integer nextIncompleteStageNo,
        String nextIncompleteStageName,
        ProjectContractLegacySummary legacySummary,
        Boolean editable,
        List<ProjectContractAction> availableActions,
        Long rowVersion
    ) {
    }
}
