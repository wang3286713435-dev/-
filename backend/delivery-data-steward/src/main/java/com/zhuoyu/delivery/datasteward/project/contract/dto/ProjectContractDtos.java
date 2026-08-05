package com.zhuoyu.delivery.datasteward.project.contract.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class ProjectContractDtos {

    private ProjectContractDtos() {
    }

    public record ProjectContractStageRequest(
        Integer stageNo,
        String stageName,
        BigDecimal plannedPercent,
        BigDecimal receivedPercent
    ) {
    }

    public record ProjectContractStageResponse(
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

    public record ProjectContractProfileResponse(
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
        List<ProjectContractStageResponse> stages,
        Integer nextIncompleteStageNo,
        String nextIncompleteStageName,
        ProjectContractLegacySummary legacySummary,
        Boolean editable,
        List<String> availableActions,
        Long rowVersion
    ) {
    }

    public record ProjectContractUpdateRequest(
        Long expectedVersion,
        String projectName,
        String contractClientName,
        BigDecimal contractAmount,
        LocalDate expectedPaymentDate,
        Integer paymentReminderLeadDays,
        String businessRemark,
        List<ProjectContractStageRequest> stages
    ) {
    }
}
