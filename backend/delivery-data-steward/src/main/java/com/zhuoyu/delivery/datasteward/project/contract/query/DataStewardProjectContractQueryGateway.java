package com.zhuoyu.delivery.datasteward.project.contract.query;

import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator.Calculation;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator.StageAllocation;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProfileRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProjectRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.StageRow;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractAction;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractLegacySummary;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractStage;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DataStewardProjectContractQueryGateway implements ProjectContractQueryGateway {

    private static final List<String> DEFAULT_STAGE_NAMES = List.of(
        "合同签订款", "项目启动款", "方案成果款", "阶段成果款", "交付验收款", "尾款"
    );

    private final ProjectContractRepository repository;
    private final ProjectContractCalculator calculator;
    private final Clock clock;

    @Autowired
    public DataStewardProjectContractQueryGateway(
        ProjectContractRepository repository,
        ProjectContractCalculator calculator
    ) {
        this(repository, calculator, Clock.systemDefaultZone());
    }

    public DataStewardProjectContractQueryGateway(
        ProjectContractRepository repository,
        ProjectContractCalculator calculator,
        Clock clock
    ) {
        this.repository = repository;
        this.calculator = calculator;
        this.clock = clock;
    }

    @Override
    public ProjectContractProfile findByProjectId(Long projectId, boolean manageable) {
        ProjectRow project = repository.findProject(projectId, false)
            .orElseThrow(DataStewardProjectContractQueryGateway::notFound);
        if (!Objects.equals(projectId, project.projectId())) {
            throw notFound();
        }
        if (!"ACTIVE".equalsIgnoreCase(project.status())) {
            throw new BusinessException(
                "PROJECT_CONTRACT_PROJECT_INACTIVE",
                "当前项目已停用",
                HttpStatus.CONFLICT
            );
        }
        ProfileRow profile = repository.findProfile(projectId, false).orElse(null);
        List<StageRow> stageRows = repository.findStages(projectId, false);
        if ((profile != null && !Objects.equals(projectId, profile.projectId()))
            || (stageRows != null && stageRows.stream()
                .anyMatch(stage -> !Objects.equals(projectId, stage.projectId())))) {
            throw notFound();
        }
        return assemble(project, profile, stageRows, manageable);
    }

    private ProjectContractProfile assemble(
        ProjectRow project,
        ProfileRow profile,
        List<StageRow> stageRows,
        boolean manageable
    ) {
        List<StageRow> orderedRows = stageRows == null ? List.of() : stageRows.stream()
            .sorted(Comparator.comparingInt(StageRow::stageNo))
            .toList();
        BigDecimal contractAmount = profile == null ? null : profile.contractAmount();
        BigDecimal receivedAmount = profile == null || profile.receivedAmount() == null
            ? BigDecimal.ZERO.setScale(2)
            : profile.receivedAmount().setScale(2, RoundingMode.HALF_UP);
        BigDecimal outstandingAmount = contractAmount == null
            ? null
            : contractAmount.subtract(receivedAmount).setScale(2, RoundingMode.HALF_UP);
        BigDecimal progress = profile == null || profile.paymentProgressPercent() == null
            ? BigDecimal.ZERO.setScale(2)
            : profile.paymentProgressPercent().setScale(2, RoundingMode.HALF_UP);
        String paymentStatus = profile == null ? "UNSET" : profile.paymentStatus();
        Integer nextStageNo = null;
        String nextStageName = null;
        List<ProjectContractStage> stages;
        if (orderedRows.isEmpty()) {
            stages = defaultStages();
        } else {
            List<StageAllocation> allocations = orderedRows.stream()
                .map(row -> new StageAllocation(
                    row.stageNo(), row.stageName(), row.plannedPercent(), row.receivedPercent()))
                .toList();
            Calculation calculation = calculator.calculate(
                contractAmount,
                profile.expectedPaymentDate(),
                LocalDate.now(clock),
                allocations
            );
            receivedAmount = calculation.receivedAmount();
            outstandingAmount = calculation.outstandingAmount();
            progress = calculation.paymentProgressPercent();
            paymentStatus = calculation.paymentStatus();
            nextStageNo = calculation.nextIncompleteStageNo();
            Map<Integer, StageRow> rowsByNo = orderedRows.stream()
                .collect(Collectors.toMap(StageRow::stageNo, Function.identity()));
            stages = allocations.stream()
                .map(stage -> stageResponse(stage, contractAmount, rowsByNo.get(stage.stageNo()).rowVersion()))
                .toList();
            nextStageName = nextStageNo == null ? null : rowsByNo.get(nextStageNo).stageName();
        }
        List<ProjectContractAction> actions = manageable
            ? List.of(ProjectContractAction.VIEW, ProjectContractAction.MANAGE)
            : List.of(ProjectContractAction.VIEW);
        return new ProjectContractProfile(
            ProjectContractQueryDtos.CONTRACT_VERSION,
            project.projectId(),
            project.projectCode(),
            project.projectName(),
            profile == null ? null : profile.contractClientName(),
            contractAmount,
            receivedAmount,
            outstandingAmount,
            progress,
            paymentStatus,
            profile == null ? null : profile.expectedPaymentDate(),
            profile == null || profile.paymentReminderLeadDays() == null
                ? 3 : profile.paymentReminderLeadDays(),
            profile == null ? null : profile.businessRemark(),
            stages,
            nextStageNo,
            nextStageName,
            legacySummary(profile, orderedRows),
            manageable,
            actions,
            profile == null ? 0L : profile.rowVersion()
        );
    }

    private static ProjectContractLegacySummary legacySummary(
        ProfileRow profile,
        List<StageRow> stages
    ) {
        if (profile == null || !stages.isEmpty()) {
            return null;
        }
        boolean hasLegacy = positive(profile.receivedAmount())
            || (profile.stagePaymentSummaryJson() != null
                && !profile.stagePaymentSummaryJson().isBlank());
        if (!hasLegacy) {
            return null;
        }
        return new ProjectContractLegacySummary(
            profile.contractAmount(),
            profile.receivedAmount(),
            profile.paymentProgressPercent(),
            true
        );
    }

    private static List<ProjectContractStage> defaultStages() {
        List<ProjectContractStage> stages = new ArrayList<>(6);
        for (int index = 0; index < DEFAULT_STAGE_NAMES.size(); index++) {
            stages.add(new ProjectContractStage(
                index + 1,
                DEFAULT_STAGE_NAMES.get(index),
                null,
                null,
                null,
                null,
                null,
                0L
            ));
        }
        return List.copyOf(stages);
    }

    private static ProjectContractStage stageResponse(
        StageAllocation stage,
        BigDecimal contractAmount,
        Long rowVersion
    ) {
        BigDecimal plannedAmount = amount(contractAmount, stage.plannedPercent());
        BigDecimal receivedAmount = amount(contractAmount, stage.receivedPercent());
        return new ProjectContractStage(
            stage.stageNo(),
            stage.stageName(),
            stage.plannedPercent(),
            stage.receivedPercent(),
            plannedAmount,
            receivedAmount,
            plannedAmount.subtract(receivedAmount).setScale(2, RoundingMode.HALF_UP),
            rowVersion
        );
    }

    private static BigDecimal amount(BigDecimal contractAmount, BigDecimal percent) {
        return contractAmount.multiply(percent)
            .divide(new BigDecimal("100.00"), 2, RoundingMode.HALF_UP);
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) > 0;
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "PROJECT_CONTRACT_NOT_FOUND",
            "项目不存在",
            HttpStatus.NOT_FOUND
        );
    }
}
