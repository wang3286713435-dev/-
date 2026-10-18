package com.zhuoyu.delivery.datasteward.project.contract.application;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class ProjectContractCalculator {

    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100.00");

    public Calculation calculate(
        BigDecimal contractAmount,
        LocalDate expectedPaymentDate,
        LocalDate today,
        List<StageAllocation> stages
    ) {
        BigDecimal normalizedContract = requireContractAmount(contractAmount);
        List<StageAllocation> normalizedStages = requireStages(stages);
        BigDecimal receivedPercent = normalizedStages.stream()
            .map(StageAllocation::receivedPercent)
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
        BigDecimal receivedAmount = normalizedContract
            .multiply(receivedPercent)
            .divide(ONE_HUNDRED, 2, RoundingMode.HALF_UP);
        BigDecimal outstandingAmount = normalizedContract.subtract(receivedAmount)
            .setScale(2, RoundingMode.HALF_UP);
        Integer nextIncomplete = normalizedStages.stream()
            .filter(stage -> stage.receivedPercent().compareTo(stage.plannedPercent()) < 0)
            .map(StageAllocation::stageNo)
            .findFirst()
            .orElse(null);
        return new Calculation(
            receivedAmount,
            outstandingAmount,
            receivedPercent,
            paymentStatus(receivedPercent, expectedPaymentDate, today),
            nextIncomplete
        );
    }

    private static BigDecimal requireContractAmount(BigDecimal value) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw invalid("PROJECT_CONTRACT_AMOUNT_INVALID", "合同总额必须大于 0");
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static List<StageAllocation> requireStages(List<StageAllocation> stages) {
        if (stages == null || stages.size() != 6) {
            throw invalid("PROJECT_CONTRACT_STAGE_COUNT_INVALID", "合同回款必须包含六个阶段");
        }
        Set<Integer> stageNos = new HashSet<>();
        BigDecimal plannedTotal = BigDecimal.ZERO;
        for (StageAllocation stage : stages) {
            if (stage == null || stage.stageNo() < 1 || stage.stageNo() > 6 || !stageNos.add(stage.stageNo())) {
                throw invalid("PROJECT_CONTRACT_STAGE_COUNT_INVALID", "阶段序号必须是互不重复的 1 至 6");
            }
            if (stage.stageName() == null || stage.stageName().isBlank() || stage.stageName().trim().length() > 128) {
                throw invalid("PROJECT_CONTRACT_STAGE_COUNT_INVALID", "阶段名称不能为空且不能超过 128 个字符");
            }
            BigDecimal planned = requirePercent(stage.plannedPercent());
            BigDecimal received = requirePercent(stage.receivedPercent());
            if (received.compareTo(planned) > 0) {
                throw invalid("PROJECT_CONTRACT_RECEIVED_PERCENT_INVALID", "阶段已回比例不能超过应收比例");
            }
            plannedTotal = plannedTotal.add(planned);
        }
        if (plannedTotal.setScale(2, RoundingMode.HALF_UP).compareTo(ONE_HUNDRED) != 0) {
            throw invalid("PROJECT_CONTRACT_PLANNED_PERCENT_TOTAL_INVALID", "六阶段应收比例合计必须为 100%");
        }
        return stages.stream()
            .sorted(java.util.Comparator.comparingInt(StageAllocation::stageNo))
            .map(stage -> new StageAllocation(
                stage.stageNo(),
                stage.stageName().trim(),
                stage.plannedPercent().setScale(2, RoundingMode.HALF_UP),
                stage.receivedPercent().setScale(2, RoundingMode.HALF_UP)
            ))
            .toList();
    }

    private static BigDecimal requirePercent(BigDecimal value) {
        if (value == null || value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(ONE_HUNDRED) > 0) {
            throw invalid("PROJECT_CONTRACT_RECEIVED_PERCENT_INVALID", "阶段比例必须在 0% 至 100% 之间");
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static String paymentStatus(
        BigDecimal receivedPercent,
        LocalDate expectedPaymentDate,
        LocalDate today
    ) {
        if (receivedPercent.compareTo(ONE_HUNDRED) >= 0) {
            return "COMPLETED";
        }
        LocalDate effectiveToday = today == null ? LocalDate.now() : today;
        if (expectedPaymentDate != null && expectedPaymentDate.isBefore(effectiveToday)) {
            return "OVERDUE";
        }
        return receivedPercent.compareTo(BigDecimal.ZERO) == 0 ? "NOT_STARTED" : "PARTIAL";
    }

    private static BusinessException invalid(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    public record StageAllocation(
        int stageNo,
        String stageName,
        BigDecimal plannedPercent,
        BigDecimal receivedPercent
    ) {
    }

    public record Calculation(
        BigDecimal receivedAmount,
        BigDecimal outstandingAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        Integer nextIncompleteStageNo
    ) {
    }
}
