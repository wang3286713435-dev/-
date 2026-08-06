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
