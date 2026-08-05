package com.zhuoyu.delivery.datasteward.project.contract.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator.Calculation;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator.StageAllocation;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractLegacySummary;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractProfileResponse;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractStageRequest;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractStageResponse;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractUpdateRequest;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProfileRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProfileWrite;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProjectRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.StageRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.StageWrite;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectContractApplicationService {

    private static final String VIEW = "PROJECT_CONTRACT:VIEW";
    private static final String MANAGE = "PROJECT_CONTRACT:MANAGE";
    private static final List<String> DEFAULT_STAGE_NAMES = List.of(
        "合同签订款", "项目启动款", "方案成果款", "阶段成果款", "交付验收款", "尾款"
    );
    private static final Set<Integer> REMINDER_LEAD_DAYS = Set.of(0, 3, 7);

    private final ProjectContractRepository repository;
    private final AuthorizationGateway authorization;
    private final AuditLogApplicationService auditLogs;
    private final ProjectContractCalculator calculator;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public ProjectContractApplicationService(
        ProjectContractRepository repository,
        AuthorizationGateway authorization,
        AuditLogApplicationService auditLogs,
        ProjectContractCalculator calculator,
        ObjectMapper objectMapper
    ) {
        this(repository, authorization, auditLogs, calculator, objectMapper, Clock.systemDefaultZone());
    }

    ProjectContractApplicationService(
        ProjectContractRepository repository,
        AuthorizationGateway authorization,
        AuditLogApplicationService auditLogs,
        ProjectContractCalculator calculator,
        ObjectMapper objectMapper,
        Clock clock
    ) {
        this.repository = repository;
        this.authorization = authorization;
        this.auditLogs = auditLogs;
        this.calculator = calculator;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public ProjectContractProfileResponse getContract(Long userId, Long projectId) {
        ProjectRow project = requireActiveProject(projectId, false);
        requirePermission(userId, projectId, VIEW);
        Optional<ProfileRow> profile = repository.findProfile(projectId, false);
        List<StageRow> stages = repository.findStages(projectId, false);
        boolean editable = authorization.isAllowed(userId, projectId, MANAGE, "PROJECT");
        return response(project, profile.orElse(null), stages, editable);
    }

    @Transactional
    public ProjectContractProfileResponse updateContract(
        Long userId,
        Long projectId,
        ProjectContractUpdateRequest request
    ) {
        ProjectRow project = requireActiveProject(projectId, true);
        requirePermission(userId, projectId, MANAGE);
        if (request == null || request.expectedVersion() == null || request.expectedVersion() < 0) {
            throw invalid("PROJECT_CONTRACT_VERSION_CONFLICT", "更新合同必须提供有效 expectedVersion");
        }
        ProfileRow before = repository.findProfile(projectId, true).orElse(null);
        List<StageRow> beforeStages = repository.findStages(projectId, true);
        long actualVersion = before == null ? 0L : before.rowVersion();
        if (request.expectedVersion() != actualVersion) {
            throw new ProjectContractVersionConflictException(response(project, before, beforeStages, true));
        }

        String projectName = normalizeText(request.projectName(), 255, "项目名称不能为空且不能超过 255 个字符", false);
        String clientName = normalizeText(request.contractClientName(), 255, "甲方不能超过 255 个字符", true);
        String remark = normalizeText(request.businessRemark(), 1000, "备注不能超过 1000 个字符", true);
        int reminderLeadDays = normalizeReminderLead(request.paymentReminderLeadDays());
        List<StageAllocation> allocations = allocations(request.stages());
        Calculation calculation = calculator.calculate(
            request.contractAmount(),
            request.expectedPaymentDate(),
            LocalDate.now(clock),
            allocations
        );
        requireLegacySummaryPreserved(before, beforeStages, calculation);

        String stageProjection = stageProjection(allocations);
        ProfileWrite profileWrite = new ProfileWrite(
            projectId,
            clientName,
            request.contractAmount().setScale(2, RoundingMode.HALF_UP),
            calculation.receivedAmount(),
            calculation.paymentProgressPercent(),
            calculation.paymentStatus(),
            request.expectedPaymentDate(),
            reminderLeadDays,
            remark,
            stageProjection,
            userId
        );
        if (repository.updateProjectName(projectId, projectName, userId) != 1) {
            throw inactive();
        }
        int profileWriteCount = before == null
            ? repository.createProfile(profileWrite)
            : repository.updateProfile(profileWrite, actualVersion);
        if (profileWriteCount != 1) {
            throw new ProjectContractVersionConflictException(latest(userId, projectId));
        }
        saveStages(projectId, userId, allocations, beforeStages);

        auditLogs.record(
            projectId,
            "data-steward",
            "project.contract.update",
            "PROJECT_CONTRACT",
            String.valueOf(projectId),
            userId,
            auditDetails(project, before, beforeStages, request, calculation, remark)
        );

        ProjectRow updatedProject = requireActiveProject(projectId, false);
        ProfileRow updatedProfile = repository.findProfile(projectId, false).orElseThrow();
        return response(updatedProject, updatedProfile, repository.findStages(projectId, false), true);
    }

    private ProjectContractProfileResponse latest(Long userId, Long projectId) {
        ProjectRow project = requireActiveProject(projectId, false);
        ProfileRow profile = repository.findProfile(projectId, false).orElse(null);
        return response(
            project,
            profile,
            repository.findStages(projectId, false),
            authorization.isAllowed(userId, projectId, MANAGE, "PROJECT")
        );
    }

    private void saveStages(
        Long projectId,
        Long userId,
        List<StageAllocation> allocations,
        List<StageRow> beforeStages
    ) {
        Map<Integer, StageRow> existing = beforeStages.stream()
            .collect(Collectors.toMap(StageRow::stageNo, Function.identity()));
        for (StageAllocation allocation : allocations) {
            StageWrite write = new StageWrite(
                projectId,
                allocation.stageNo(),
                allocation.stageName(),
                allocation.plannedPercent(),
                allocation.receivedPercent(),
                userId
            );
            StageRow row = existing.get(allocation.stageNo());
            int affected = row == null
                ? repository.createStage(write)
                : repository.updateStage(write, row.stageId(), row.rowVersion());
            if (affected != 1) {
                throw new ProjectContractVersionConflictException(latest(userId, projectId));
            }
        }
    }

    private ProjectContractProfileResponse response(
        ProjectRow project,
        ProfileRow profile,
        List<StageRow> stageRows,
        boolean editable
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
        List<ProjectContractStageResponse> stages;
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
        List<String> actions = editable ? List.of("VIEW", "MANAGE") : List.of("VIEW");
        return new ProjectContractProfileResponse(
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
            editable,
            actions,
            profile == null ? 0L : profile.rowVersion()
        );
    }

    private static ProjectContractLegacySummary legacySummary(ProfileRow profile, List<StageRow> stages) {
        if (profile == null || !stages.isEmpty()) {
            return null;
        }
        boolean hasLegacy = positive(profile.receivedAmount())
            || (profile.stagePaymentSummaryJson() != null && !profile.stagePaymentSummaryJson().isBlank());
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

    private static List<ProjectContractStageResponse> defaultStages() {
        List<ProjectContractStageResponse> stages = new ArrayList<>(6);
        for (int index = 0; index < DEFAULT_STAGE_NAMES.size(); index++) {
            stages.add(new ProjectContractStageResponse(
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

    private static ProjectContractStageResponse stageResponse(
        StageAllocation stage,
        BigDecimal contractAmount,
        Long rowVersion
    ) {
        BigDecimal plannedAmount = amount(contractAmount, stage.plannedPercent());
        BigDecimal receivedAmount = amount(contractAmount, stage.receivedPercent());
        return new ProjectContractStageResponse(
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

    private static List<StageAllocation> allocations(List<ProjectContractStageRequest> stages) {
        if (stages == null) {
            return List.of();
        }
        return stages.stream()
            .map(stage -> new StageAllocation(
                stage.stageNo() == null ? 0 : stage.stageNo(),
                stage.stageName(),
                stage.plannedPercent(),
                stage.receivedPercent()
            ))
            .toList();
    }

    private void requireLegacySummaryPreserved(
        ProfileRow profile,
        List<StageRow> currentStages,
        Calculation calculation
    ) {
        if (profile == null || !currentStages.isEmpty() || !positive(profile.receivedAmount())) {
            return;
        }
        BigDecimal legacyReceived = profile.receivedAmount().setScale(2, RoundingMode.HALF_UP);
        if (legacyReceived.compareTo(calculation.receivedAmount()) != 0) {
            throw invalid(
                "PROJECT_CONTRACT_LEGACY_SUMMARY_MISMATCH",
                "首次配置六阶段时，阶段已回款合计必须与历史已回款一致"
            );
        }
    }

    private ProjectRow requireActiveProject(Long projectId, boolean forUpdate) {
        ProjectRow project = repository.findProject(projectId, forUpdate)
            .orElseThrow(() -> new BusinessException(
                "PROJECT_CONTRACT_NOT_FOUND", "项目不存在", HttpStatus.NOT_FOUND));
        if (!"ACTIVE".equalsIgnoreCase(project.status())) {
            throw inactive();
        }
        return project;
    }

    private void requirePermission(Long userId, Long projectId, String permission) {
        try {
            authorization.requireAllowed(userId, projectId, permission, "PROJECT");
        } catch (BusinessException exception) {
            throw new BusinessException(
                "PROJECT_CONTRACT_FORBIDDEN", "当前账号无权访问项目合同额", HttpStatus.FORBIDDEN);
        }
    }

    private static int normalizeReminderLead(Integer value) {
        int normalized = value == null ? 3 : value;
        if (!REMINDER_LEAD_DAYS.contains(normalized)) {
            throw invalid("PROJECT_CONTRACT_REMINDER_LEAD_INVALID", "提醒提前量只能是 0、3 或 7 天");
        }
        return normalized;
    }

    private static String normalizeText(String value, int maxLength, String message, boolean nullable) {
        if (value == null || value.isBlank()) {
            if (nullable) {
                return null;
            }
            throw invalid("PROJECT_CONTRACT_NAME_INVALID", message);
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw invalid("PROJECT_CONTRACT_NAME_INVALID", message);
        }
        return normalized;
    }

    private String stageProjection(List<StageAllocation> stages) {
        try {
            return objectMapper.writeValueAsString(stages);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize project contract stages", exception);
        }
    }

    private static Map<String, Object> auditDetails(
        ProjectRow beforeProject,
        ProfileRow beforeProfile,
        List<StageRow> beforeStages,
        ProjectContractUpdateRequest request,
        Calculation calculation,
        String normalizedRemark
    ) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("projectNameChanged", !beforeProject.projectName().equals(request.projectName().trim()));
        details.put("contractClientChanged", !java.util.Objects.equals(
            beforeProfile == null ? null : beforeProfile.contractClientName(), request.contractClientName()));
        details.put("previousContractAmount", beforeProfile == null ? null : beforeProfile.contractAmount());
        details.put("contractAmount", request.contractAmount());
        details.put("previousReceivedAmount", beforeProfile == null ? null : beforeProfile.receivedAmount());
        details.put("receivedAmount", calculation.receivedAmount());
        details.put("paymentProgressPercent", calculation.paymentProgressPercent());
        details.put("stageCountBefore", beforeStages.size());
        details.put("stageCount", request.stages() == null ? 0 : request.stages().size());
        details.put("expectedPaymentDate", request.expectedPaymentDate());
        details.put("paymentReminderLeadDays", request.paymentReminderLeadDays() == null
            ? 3 : request.paymentReminderLeadDays());
        details.put("remarkChanged", !java.util.Objects.equals(
            beforeProfile == null ? null : beforeProfile.businessRemark(), normalizedRemark));
        details.put("remarkLength", normalizedRemark == null ? 0 : normalizedRemark.length());
        return Collections.unmodifiableMap(details);
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) > 0;
    }

    private static BusinessException inactive() {
        return new BusinessException(
            "PROJECT_CONTRACT_PROJECT_INACTIVE", "当前项目已停用", HttpStatus.CONFLICT);
    }

    private static BusinessException invalid(String code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }
}
