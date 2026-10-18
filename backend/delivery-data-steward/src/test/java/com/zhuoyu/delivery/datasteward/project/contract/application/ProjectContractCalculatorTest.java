package com.zhuoyu.delivery.datasteward.project.contract.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator.Calculation;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator.StageAllocation;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProjectContractCalculatorTest {

    @Test
    void calculatesAmountsProgressStatusAndNextIncompleteStage() {
        ProjectContractCalculator calculator = new ProjectContractCalculator();

        Calculation result = calculator.calculate(
            new BigDecimal("1000000.00"),
            LocalDate.of(2026, 8, 20),
            LocalDate.of(2026, 8, 5),
            List.of(
                stage(1, "合同签订款", "20.00", "20.00"),
                stage(2, "项目启动款", "20.00", "20.00"),
                stage(3, "方案成果款", "20.00", "0.00"),
                stage(4, "阶段成果款", "20.00", "0.00"),
                stage(5, "交付验收款", "15.00", "0.00"),
                stage(6, "尾款", "5.00", "0.00")
            )
        );

        assertThat(result.receivedAmount()).isEqualByComparingTo("400000.00");
        assertThat(result.outstandingAmount()).isEqualByComparingTo("600000.00");
        assertThat(result.paymentProgressPercent()).isEqualByComparingTo("40.00");
        assertThat(result.paymentStatus()).isEqualTo("PARTIAL");
        assertThat(result.nextIncompleteStageNo()).isEqualTo(3);
    }

    @Test
    void rejectsPlannedPercentWhenSixStagesDoNotTotalOneHundred() {
        ProjectContractCalculator calculator = new ProjectContractCalculator();

        assertThatThrownBy(() -> calculator.calculate(
            new BigDecimal("1000000.00"),
            null,
            LocalDate.of(2026, 8, 5),
            List.of(
                stage(1, "阶段一", "10.00", "0.00"),
                stage(2, "阶段二", "10.00", "0.00"),
                stage(3, "阶段三", "10.00", "0.00"),
                stage(4, "阶段四", "10.00", "0.00"),
                stage(5, "阶段五", "10.00", "0.00"),
                stage(6, "阶段六", "10.00", "0.00")
            )
        )).extracting("code")
            .isEqualTo("PROJECT_CONTRACT_PLANNED_PERCENT_TOTAL_INVALID");
    }

    @Test
    void rejectsReceivedPercentAboveItsStagePlan() {
        ProjectContractCalculator calculator = new ProjectContractCalculator();

        assertThatThrownBy(() -> calculator.calculate(
            new BigDecimal("1000000.00"),
            null,
            LocalDate.of(2026, 8, 5),
            List.of(
                stage(1, "阶段一", "20.00", "21.00"),
                stage(2, "阶段二", "20.00", "0.00"),
                stage(3, "阶段三", "20.00", "0.00"),
                stage(4, "阶段四", "20.00", "0.00"),
                stage(5, "阶段五", "15.00", "0.00"),
                stage(6, "阶段六", "5.00", "0.00")
            )
        )).extracting("code")
            .isEqualTo("PROJECT_CONTRACT_RECEIVED_PERCENT_INVALID");
    }

    @Test
    void marksAnIncompletePastDueContractOverdueAndAFullContractCompleted() {
        ProjectContractCalculator calculator = new ProjectContractCalculator();
        List<StageAllocation> partial = List.of(
            stage(1, "阶段一", "20.00", "20.00"),
            stage(2, "阶段二", "20.00", "0.00"),
            stage(3, "阶段三", "20.00", "0.00"),
            stage(4, "阶段四", "20.00", "0.00"),
            stage(5, "阶段五", "15.00", "0.00"),
            stage(6, "阶段六", "5.00", "0.00")
        );
        List<StageAllocation> completed = partial.stream()
            .map(stage -> new StageAllocation(
                stage.stageNo(), stage.stageName(), stage.plannedPercent(), stage.plannedPercent()))
            .toList();

        assertThat(calculator.calculate(
            new BigDecimal("1000000.00"),
            LocalDate.of(2026, 8, 4),
            LocalDate.of(2026, 8, 5),
            partial
        ).paymentStatus()).isEqualTo("OVERDUE");
        assertThat(calculator.calculate(
            new BigDecimal("1000000.00"),
            LocalDate.of(2026, 8, 4),
            LocalDate.of(2026, 8, 5),
            completed
        ).paymentStatus()).isEqualTo("COMPLETED");
    }

    private static StageAllocation stage(
        int stageNo,
        String stageName,
        String plannedPercent,
        String receivedPercent
    ) {
        return new StageAllocation(
            stageNo,
            stageName,
            new BigDecimal(plannedPercent),
            new BigDecimal(receivedPercent)
        );
    }
}
