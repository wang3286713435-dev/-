package com.zhuoyu.delivery.datasteward.project.application;

import com.zhuoyu.delivery.datasteward.nas.metadata.NasManagedProjectWriteGuard;
import org.springframework.beans.factory.annotation.Autowired;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportRowPreview;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfilePublicResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileView;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectMembersSummaryResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectBusinessProfileApplicationService {

    private static final String MODULE_CODE = "data-steward";
    private static final Set<String> PAYMENT_STATUSES = Set.of(
        "UNSET", "NOT_STARTED", "PARTIAL", "COMPLETED", "OVERDUE"
    );

    private NasManagedProjectWriteGuard nasMetadataGuard;
    @Autowired
    void configureNasMetadataGuard(NasManagedProjectWriteGuard guard) {
        this.nasMetadataGuard = guard;
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final AuditLogApplicationService auditLogApplicationService;
    private final SystemRoleApplicationService systemRoles;

    public ProjectBusinessProfileApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        AuditLogApplicationService auditLogApplicationService,
        SystemRoleApplicationService systemRoles
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogApplicationService = auditLogApplicationService;
        this.systemRoles = systemRoles;
    }

    public ProjectBusinessProfileView getBusinessProfile(Long userId, Long projectId) {
        ProjectCore project = requireActiveProject(projectId);
        requireProjectReadable(userId, projectId);
        ProjectMembersSummaryResponse membersSummary = membersSummary(userId, projectId);
        boolean editable = canEditProject(userId, projectId);
        if (!editable) {
            return new ProjectBusinessProfilePublicResponse(
                project.projectId(),
                project.projectCode(),
                project.projectName(),
                membersSummary
            );
        }
        return response(project, findProfile(projectId), membersSummary, true, true);
    }

    public ProjectMembersSummaryResponse membersSummary(Long userId, Long projectId) {
        requireActiveProject(projectId);
        requireProjectReadable(userId, projectId);
        return jdbcTemplate.query("""
            SELECT COUNT(DISTINCT upr.user_id) AS member_count,
                   COUNT(DISTINCT CASE WHEN r.code IN ('PROJECT_OWNER', 'PROJECT_ADMIN') THEN upr.user_id END)
                       AS project_admin_count,
                   COUNT(DISTINCT CASE WHEN r.code IN ('DELIVERY_MEMBER', 'DELIVERY_ENGINEER') THEN upr.user_id END)
                       AS delivery_engineer_count,
                   COUNT(DISTINCT CASE WHEN r.code IN ('OBSERVER', 'PROJECT_VIEWER') THEN upr.user_id END)
                       AS viewer_count
            FROM core_user_project_roles upr
            JOIN core_users u ON u.id = upr.user_id
                AND u.deleted = 0
                AND u.status = 'ACTIVE'
            JOIN core_roles r ON r.id = upr.role_id AND r.deleted = 0
            WHERE upr.project_id = :projectId
              AND upr.deleted = 0
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) ->
            new ProjectMembersSummaryResponse(
                rs.getInt("member_count"),
                rs.getInt("project_admin_count"),
                rs.getInt("delivery_engineer_count"),
                rs.getInt("viewer_count")
            )
        ).stream().findFirst().orElse(new ProjectMembersSummaryResponse(0, 0, 0, 0));
    }

    public ProjectBusinessProfileImportResponse previewBusinessProfileImport(
        Long userId,
        ProjectBusinessProfileImportRequest request
    ) {
        requireSuperAdmin(userId);
        return buildBusinessProfileImport(userId, request, false);
    }

    @Transactional
    public ProjectBusinessProfileImportResponse applyBusinessProfileImport(
        Long userId,
        ProjectBusinessProfileImportRequest request
    ) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_IMPORT_NOT_CONFIRMED",
                "导入项目属性前需要先确认", HttpStatus.BAD_REQUEST);
        }
        return buildBusinessProfileImport(userId, request, true);
    }

    @Transactional
    public ProjectBusinessProfileResponse updateBusinessProfile(
        Long userId,
        Long projectId,
        ProjectBusinessProfileUpdateRequest request
    ) {
        ProjectCore project = requireActiveProject(projectId);
        requireProjectEditable(userId, projectId);
        NormalizedProfile normalized = normalize(request);
        long expectedVersion = requireExpectedVersion(request);
        if (nasMetadataGuard != null) {
            nasMetadataGuard.requireDirectProfileWriteAllowed(projectId);
        }
        ProfileRow before = findProfile(projectId);
        if (hasPaymentStageLedger(projectId)) {
            normalized = preserveAndValidateStageDerivedFields(request, normalized, before);
        }
        MapSqlParameterSource params = writeParams(projectId, userId, expectedVersion, normalized);
        int affected = expectedVersion == 0L && before == null
            ? createProfile(params)
            : updateProfile(params);
        if (affected != 1) {
            ProfileRow latest = findCurrentProfile(projectId);
            throw new ProjectBusinessProfileVersionConflictException(
                response(project, latest, membersSummary(userId, projectId), true, true)
            );
        }
        ProfileRow after = findCurrentProfile(projectId);
        auditLogApplicationService.record(projectId, MODULE_CODE, "project.business-profile.update",
            "PROJECT_BUSINESS_PROFILE", String.valueOf(projectId), userId, auditDetails(before, after));
        return response(project, after, membersSummary(userId, projectId), true, true);
    }

    private int updateProfile(MapSqlParameterSource params) {
        return jdbcTemplate.update("""
            UPDATE core_project_business_profiles
            SET contract_client_name = :contractClientName,
                budget_amount = :budgetAmount,
                contract_amount = :contractAmount,
                received_amount = :receivedAmount,
                project_progress_percent = :projectProgressPercent,
                source_payment_progress_percent = :sourcePaymentProgressPercent,
                payment_status = :paymentStatus,
                expected_payment_date = :expectedPaymentDate,
                planned_start_date = :plannedStartDate,
                planned_delivery_date = :plannedDeliveryDate,
                actual_delivery_date = :actualDeliveryDate,
                currency_code = :currencyCode,
                business_remark = :businessRemark,
                stage_payment_summary_json = :stagePaymentSummaryJson,
                feishu_record_id = :feishuRecordId,
                profile_source = :profileSource,
                last_sync_direction = :lastSyncDirection,
                last_synced_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE project_id = :projectId
              AND row_version = :expectedVersion
              AND deleted = 0
            """, params);
    }

    private int createProfile(MapSqlParameterSource params) {
        try {
            return jdbcTemplate.update("""
            INSERT INTO core_project_business_profiles (
                project_id, contract_client_name, budget_amount, contract_amount, received_amount,
                project_progress_percent, source_payment_progress_percent, payment_status,
                expected_payment_date, planned_start_date, planned_delivery_date, actual_delivery_date,
                currency_code, business_remark, row_version, stage_payment_summary_json, feishu_record_id,
                profile_source, last_sync_direction, last_synced_at, created_by, updated_by, deleted
            ) VALUES (
                :projectId, :contractClientName, :budgetAmount, :contractAmount, :receivedAmount,
                :projectProgressPercent, :sourcePaymentProgressPercent, :paymentStatus,
                :expectedPaymentDate, :plannedStartDate, :plannedDeliveryDate, :actualDeliveryDate,
                :currencyCode, :businessRemark, 1, :stagePaymentSummaryJson, :feishuRecordId,
                :profileSource, :lastSyncDirection, CURRENT_TIMESTAMP, :operatorId, :operatorId, 0
            )
            """, params);
        } catch (DuplicateKeyException ignored) {
            return 0;
        }
    }

    private MapSqlParameterSource writeParams(
        Long projectId,
        Long userId,
        long expectedVersion,
        NormalizedProfile normalized
    ) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("expectedVersion", expectedVersion)
            .addValue("contractClientName", normalized.contractClientName())
            .addValue("budgetAmount", normalized.budgetAmount())
            .addValue("contractAmount", normalized.contractAmount())
            .addValue("receivedAmount", normalized.receivedAmount())
            .addValue("projectProgressPercent", normalized.projectProgressPercent())
            .addValue("sourcePaymentProgressPercent", normalized.sourcePaymentProgressPercent())
            .addValue("paymentStatus", normalized.paymentStatus())
            .addValue("expectedPaymentDate", normalized.expectedPaymentDate())
            .addValue("plannedStartDate", normalized.plannedStartDate())
            .addValue("plannedDeliveryDate", normalized.plannedDeliveryDate())
            .addValue("actualDeliveryDate", normalized.actualDeliveryDate())
            .addValue("currencyCode", normalized.currencyCode())
            .addValue("businessRemark", normalized.businessRemark())
            .addValue("stagePaymentSummaryJson", normalized.stagePaymentSummaryJson())
            .addValue("feishuRecordId", normalized.feishuRecordId())
            .addValue("profileSource", normalized.feishuRecordId() == null ? "PLATFORM" : "FEISHU")
            .addValue("lastSyncDirection", normalized.feishuRecordId() == null ? "MANUAL" : "FEISHU_TO_PLATFORM")
            .addValue("operatorId", userId);
    }

    private ProjectBusinessProfileImportResponse buildBusinessProfileImport(
        Long userId,
        ProjectBusinessProfileImportRequest request,
        boolean apply
    ) {
        if (request == null || request.csvText() == null || request.csvText().isBlank()) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_IMPORT_EMPTY",
                "导入内容不能为空", HttpStatus.BAD_REQUEST);
        }
        String sourceName = request.sourceName() == null || request.sourceName().isBlank()
            ? "FEISHU_PROJECT_STATISTICS"
            : request.sourceName().trim();
        List<List<String>> records = parseCsv(request.csvText());
        if (records.size() < 2) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_IMPORT_NO_DATA",
                "导入表至少需要表头和一行项目数据", HttpStatus.BAD_REQUEST);
        }
        if (records.size() > 1001) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_IMPORT_TOO_MANY_ROWS",
                "单次最多预览 1000 行项目属性", HttpStatus.BAD_REQUEST);
        }

        Map<String, Integer> headers = headerIndexes(records.getFirst());
        List<ProjectCore> projects = activeProjects();
        Map<String, ProjectCore> byCode = new HashMap<>();
        Map<String, List<ProjectCore>> byName = new HashMap<>();
        for (ProjectCore project : projects) {
            byCode.put(normalizeKey(project.projectCode()), project);
            byName.computeIfAbsent(normalizeKey(project.projectName()), key -> new ArrayList<>()).add(project);
        }
        Map<String, ProjectCore> byFeishuRecordId = activeFeishuBindingsByRecordId();

        List<ProjectBusinessProfileImportRowPreview> rows = new ArrayList<>();
        int matchedCount = 0;
        int unmatchedCount = 0;
        int invalidCount = 0;
        int changedCount = 0;
        int unchangedCount = 0;
        int appliedCount = 0;

        for (int i = 1; i < records.size(); i++) {
            List<String> row = records.get(i);
            if (row.stream().allMatch(cell -> cell == null || cell.isBlank())) {
                continue;
            }
            ImportCandidate candidate = candidateFromRow(i + 1, sourceName, headers, row, byCode, byName, byFeishuRecordId);
            ProjectBusinessProfileImportRowPreview preview = candidate.preview();
            if ("INVALID".equals(preview.matchStatus())) {
                invalidCount++;
            } else if (preview.matchedProjectId() == null) {
                unmatchedCount++;
            } else {
                matchedCount++;
                if ("UNCHANGED".equals(preview.action())) {
                    unchangedCount++;
                } else {
                    changedCount++;
                    if (apply) {
                        if (nasMetadataGuard != null) {
                            nasMetadataGuard.requireExternalWriteAllowed(preview.matchedProjectId());
                        }
                        updateBusinessProfile(userId, preview.matchedProjectId(), candidate.request());
                        appliedCount++;
                    }
                }
            }
            rows.add(preview);
        }

        if (apply) {
            auditLogApplicationService.record(null, MODULE_CODE, "project.business-profile.import",
                "PROJECT_BUSINESS_PROFILE_IMPORT", sourceName, userId, Map.of(
                    "sourceName", sourceName,
                    "totalCount", rows.size(),
                    "matchedCount", matchedCount,
                    "appliedCount", appliedCount
                ));
        }

        return new ProjectBusinessProfileImportResponse(
            sourceName,
            apply,
            rows.size(),
            matchedCount,
            unmatchedCount,
            invalidCount,
            changedCount,
            unchangedCount,
            appliedCount,
            rows
        );
    }

    private ImportCandidate candidateFromRow(
        int rowNo,
        String sourceName,
        Map<String, Integer> headers,
        List<String> row,
        Map<String, ProjectCore> byCode,
        Map<String, List<ProjectCore>> byName,
        Map<String, ProjectCore> byFeishuRecordId
    ) {
        String projectCode = cell(row, headers, "项目编号", "项目编码", "编号", "projectcode", "code");
        String projectName = cell(row, headers, "项目名称", "项目名", "项目", "projectname", "name");
        String feishuRecordId = cell(row, headers, "飞书记录ID", "记录ID", "recordid", "record_id", "feishurecordid");
        String clientName = cell(row, headers, "合同甲方", "甲方", "客户", "建设单位", "owner");
        BigDecimal budgetAmount = parseAmount(cell(row, headers, "预算", "预算金额", "budgetamount"));
        BigDecimal contractAmount = parseAmount(cell(row, headers, "合同总额", "合同金额", "合同额", "contractamount"));
        String currencyCode = normalizeCurrencyForImport(cell(row, headers, "币种", "货币", "currency", "currencycode"));
        BigDecimal rawPaymentProgress = parsePercent(cell(row, headers, "回款进度", "收款进度", "paymentprogress"));
        BigDecimal projectProgress = parsePercent(cell(row, headers, "项目进度", "整体进度", "projectprogress"));
        BigDecimal stageAmount = stageAmountSum(headers, row);
        BigDecimal receivedAmount = stageAmount;
        if (receivedAmount == null) {
            receivedAmount = parseAmount(cell(row, headers, "已回款", "已收款", "已收金额", "receivedamount"));
        }
        if (receivedAmount == null && contractAmount != null && rawPaymentProgress != null) {
            receivedAmount = contractAmount.multiply(rawPaymentProgress)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        }
        BigDecimal paymentProgress = receivedAmount != null && contractAmount != null && contractAmount.compareTo(BigDecimal.ZERO) > 0
            ? paymentProgressPercent(receivedAmount, contractAmount)
            : rawPaymentProgress;
        LocalDate expectedPaymentDate = parseDate(cell(row, headers, "预计回款日期", "预计回款", "回款日期"));
        LocalDate plannedDeliveryDate = parseDate(cell(row, headers, "计划交付日期", "计划交付", "交付时间", "交付日期"));

        if ((projectCode == null || projectCode.isBlank()) && (projectName == null || projectName.isBlank())) {
            return invalidCandidate(rowNo, projectCode, projectName, "PROJECT_MATCH_KEY_MISSING",
                "缺少项目编号和项目名称，无法匹配平台项目");
        }

        ProjectCore matchedProject = null;
        String matchStatus = "UNMATCHED";
        String errorCode = null;
        String errorMessage = null;
        if (feishuRecordId != null && !feishuRecordId.isBlank()) {
            matchedProject = byFeishuRecordId.get(feishuRecordId);
            if (matchedProject != null) {
                matchStatus = "MATCHED_BY_FEISHU_BINDING";
            }
        }
        if (projectCode != null && !projectCode.isBlank()) {
            ProjectCore codeMatchedProject = byCode.get(normalizeKey(projectCode));
            if (matchedProject == null && codeMatchedProject != null) {
                matchedProject = codeMatchedProject;
                matchStatus = "MATCHED_BY_CODE";
            }
        }
        if (matchedProject == null && projectName != null && !projectName.isBlank()) {
            List<ProjectCore> matches = byName.getOrDefault(normalizeKey(projectName), List.of());
            if (matches.size() == 1) {
                matchedProject = matches.getFirst();
                matchStatus = "MATCHED_BY_NAME";
            } else if (matches.size() > 1) {
                matchStatus = "INVALID";
                errorCode = "PROJECT_NAME_AMBIGUOUS";
                errorMessage = "项目名称匹配到多个平台项目，请先补充项目编号";
            }
        }
        if (matchedProject == null && errorCode == null) {
            errorCode = "PROJECT_NOT_MATCHED";
            errorMessage = "平台中没有找到对应项目，不会自动创建或覆盖";
        }

        String paymentStatus = inferPaymentStatus(contractAmount, receivedAmount, expectedPaymentDate);
        String stagePaymentJson = stagePaymentSummaryJson(headers, row);
        String businessRemark = businessRemark(sourceName, clientName, projectProgress, paymentProgress);
        ProfileRow current = matchedProject != null && !"INVALID".equals(matchStatus)
            ? findProfile(matchedProject.projectId())
            : null;
        ProjectBusinessProfileUpdateRequest updateRequest = new ProjectBusinessProfileUpdateRequest(
            current == null ? 0L : current.rowVersion(),
            budgetAmount,
            contractAmount,
            receivedAmount,
            blankToNull(clientName),
            projectProgress,
            paymentProgress,
            paymentStatus,
            expectedPaymentDate,
            null,
            plannedDeliveryDate,
            null,
            currencyCode,
            businessRemark,
            stagePaymentJson,
            blankToNull(feishuRecordId)
        );

        List<String> changes = new ArrayList<>();
        String action = "SKIP";
        if (matchedProject != null && !"INVALID".equals(matchStatus)) {
            changes = changes(current, updateRequest);
            action = changes.isEmpty() ? "UNCHANGED" : (current == null ? "CREATE" : "UPDATE");
        }

        return new ImportCandidate(updateRequest, new ProjectBusinessProfileImportRowPreview(
            rowNo,
            blankToNull(projectCode),
            blankToNull(projectName),
            matchedProject == null ? null : matchedProject.projectId(),
            matchedProject == null ? null : matchedProject.projectCode(),
            matchedProject == null ? null : matchedProject.projectName(),
            matchStatus,
            action,
            errorCode,
            errorMessage,
            contractAmount,
            receivedAmount,
            paymentProgress,
            projectProgress,
            blankToNull(clientName),
            stagePaymentJson,
            blankToNull(feishuRecordId),
            paymentStatus,
            currencyCode,
            expectedPaymentDate,
            plannedDeliveryDate,
            businessRemark,
            changes
        ));
    }

    private ImportCandidate invalidCandidate(int rowNo, String projectCode, String projectName, String errorCode, String errorMessage) {
        ProjectBusinessProfileUpdateRequest emptyRequest = new ProjectBusinessProfileUpdateRequest(
            0L, null, null, null, null, null, null, "UNSET", null, null, null, null, "CNY", null, null, null);
        return new ImportCandidate(emptyRequest, new ProjectBusinessProfileImportRowPreview(
            rowNo, blankToNull(projectCode), blankToNull(projectName), null, null, null,
            "INVALID", "SKIP", errorCode, errorMessage, null, null, null, null,
            null, null, null, "UNSET", "CNY", null, null, null, List.of()
        ));
    }

    private List<ProjectCore> activeProjects() {
        return jdbcTemplate.query("""
            SELECT id, code, name
            FROM core_projects
            WHERE deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            ORDER BY id
            """, new MapSqlParameterSource(), (rs, rowNum) -> new ProjectCore(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name")
        ));
    }

    private Map<String, ProjectCore> activeFeishuBindingsByRecordId() {
        List<FeishuBindingProject> rows = jdbcTemplate.query("""
            SELECT b.feishu_record_id, p.id, p.code, p.name
            FROM core_project_feishu_sync_bindings b
            JOIN core_projects p ON p.id = b.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE b.deleted = 0
              AND b.sync_status = 'BOUND'
            """, new MapSqlParameterSource(), (rs, rowNum) -> new FeishuBindingProject(
            rs.getString("feishu_record_id"),
            new ProjectCore(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name")
            )
        ));
        Map<String, ProjectCore> result = new HashMap<>();
        for (FeishuBindingProject row : rows) {
            result.put(row.feishuRecordId(), row.project());
        }
        return result;
    }

    private void requireSuperAdmin(Long userId) {
        if (isSuperAdmin(userId)) {
            return;
        }
        throw new BusinessException("PROJECT_BUSINESS_PROFILE_IMPORT_FORBIDDEN",
            "只有超级管理员可以批量导入项目属性", HttpStatus.FORBIDDEN);
    }

    private Map<String, Integer> headerIndexes(List<String> headerRow) {
        Map<String, Integer> headers = new LinkedHashMap<>();
        for (int i = 0; i < headerRow.size(); i++) {
            headers.put(normalizeHeader(headerRow.get(i)), i);
        }
        return headers;
    }

    private String cell(List<String> row, Map<String, Integer> headers, String... names) {
        for (String name : names) {
            Integer index = headers.get(normalizeHeader(name));
            if (index != null && index >= 0 && index < row.size()) {
                return blankToNull(row.get(index));
            }
        }
        return null;
    }

    private String normalizeHeader(String value) {
        if (value == null) {
            return "";
        }
        return value
            .replace("\uFEFF", "")
            .replaceAll("[\\s　:：/\\\\()（）\\[\\]【】_-]", "")
            .trim()
            .toLowerCase(Locale.ROOT);
    }

    private String normalizeKey(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("\\s+", "").trim().toLowerCase(Locale.ROOT);
    }

    private String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private BigDecimal parseAmount(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim()
            .replace("人民币", "")
            .replace("RMB", "")
            .replace("CNY", "")
            .replace("￥", "")
            .replace("¥", "")
            .replace(",", "")
            .replace("，", "")
            .replace(" ", "");
        BigDecimal multiplier = BigDecimal.ONE;
        if (normalized.endsWith("万")) {
            multiplier = BigDecimal.valueOf(10_000);
            normalized = normalized.substring(0, normalized.length() - 1);
        } else if (normalized.endsWith("亿")) {
            multiplier = BigDecimal.valueOf(100_000_000);
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        normalized = normalized.replaceAll("[^0-9.\\-]", "");
        if (normalized.isBlank() || "-".equals(normalized) || ".".equals(normalized)) {
            return null;
        }
        try {
            return new BigDecimal(normalized).multiply(multiplier).setScale(2, RoundingMode.HALF_UP);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private BigDecimal parsePercent(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim()
            .replace("%", "")
            .replace("％", "")
            .replace(",", "")
            .replace("，", "")
            .replaceAll("[^0-9.\\-]", "");
        if (normalized.isBlank() || "-".equals(normalized) || ".".equals(normalized)) {
            return null;
        }
        try {
            BigDecimal percent = new BigDecimal(normalized);
            if (percent.compareTo(BigDecimal.ZERO) < 0) {
                return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            }
            if (percent.compareTo(BigDecimal.valueOf(100)) > 0) {
                return BigDecimal.valueOf(100).setScale(2, RoundingMode.HALF_UP);
            }
            return percent.setScale(2, RoundingMode.HALF_UP);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private BigDecimal stageAmountSum(Map<String, Integer> headers, List<String> row) {
        BigDecimal total = BigDecimal.ZERO;
        boolean found = false;
        for (Map.Entry<String, Integer> entry : headers.entrySet()) {
            String header = entry.getKey();
            if (!header.contains("阶段") && !header.matches("第[一二三四五六七八九十0-9]+.*")) {
                continue;
            }
            int index = entry.getValue();
            if (index < 0 || index >= row.size()) {
                continue;
            }
            BigDecimal amount = parseAmount(row.get(index));
            if (amount != null) {
                total = total.add(amount);
                found = true;
            }
        }
        return found ? total.setScale(2, RoundingMode.HALF_UP) : null;
    }

    private String stagePaymentSummaryJson(Map<String, Integer> headers, List<String> row) {
        List<Map<String, Object>> stages = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : headers.entrySet()) {
            String header = entry.getKey();
            if (!header.contains("阶段") && !header.matches("第[一二三四五六七八九十0-9]+.*")) {
                continue;
            }
            int index = entry.getValue();
            if (index < 0 || index >= row.size()) {
                continue;
            }
            String rawValue = blankToNull(row.get(index));
            BigDecimal amount = parseAmount(rawValue);
            if (rawValue == null && amount == null) {
                continue;
            }
            Map<String, Object> stage = new LinkedHashMap<>();
            stage.put("field", header);
            stage.put("rawValue", rawValue);
            stage.put("amount", amount);
            stages.add(stage);
        }
        if (stages.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < stages.size(); i++) {
            Map<String, Object> stage = stages.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append('{')
                .append("\"field\":\"").append(jsonEscape(String.valueOf(stage.get("field")))).append("\",")
                .append("\"rawValue\":");
            Object rawValue = stage.get("rawValue");
            if (rawValue == null) {
                sb.append("null");
            } else {
                sb.append('"').append(jsonEscape(String.valueOf(rawValue))).append('"');
            }
            sb.append(",\"amount\":");
            Object amount = stage.get("amount");
            if (amount == null) {
                sb.append("null");
            } else {
                sb.append('"').append(amount).append('"');
            }
            sb.append('}');
        }
        sb.append(']');
        return sb.length() > 4000 ? sb.substring(0, 4000) : sb.toString();
    }

    private String jsonEscape(String value) {
        return value == null ? "" : value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r");
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        List<DateTimeFormatter> formatters = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("yyyy.M.d"),
            DateTimeFormatter.ofPattern("yyyy年M月d日")
        );
        for (DateTimeFormatter formatter : formatters) {
            try {
                return LocalDate.parse(normalized, formatter);
            } catch (DateTimeParseException ignored) {
                // try next format
            }
        }
        return null;
    }

    private String normalizeCurrencyForImport(String value) {
        if (value == null || value.isBlank()) {
            return "CNY";
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if ("人民币".equals(normalized) || "¥".equals(normalized) || "RMB".equals(normalized)) {
            return "CNY";
        }
        return normalized.length() > 16 ? normalized.substring(0, 16) : normalized;
    }

    private String inferPaymentStatus(BigDecimal contractAmount, BigDecimal receivedAmount, LocalDate expectedPaymentDate) {
        if (contractAmount == null && receivedAmount == null) {
            return "UNSET";
        }
        BigDecimal received = receivedAmount == null ? BigDecimal.ZERO : receivedAmount;
        BigDecimal contract = contractAmount == null ? BigDecimal.ZERO : contractAmount;
        if (contract.compareTo(BigDecimal.ZERO) > 0 && received.compareTo(contract) >= 0) {
            return "COMPLETED";
        }
        if (expectedPaymentDate != null && expectedPaymentDate.isBefore(LocalDate.now()) && received.compareTo(contract) < 0) {
            return "OVERDUE";
        }
        if (received.compareTo(BigDecimal.ZERO) > 0) {
            return "PARTIAL";
        }
        return "NOT_STARTED";
    }

    private String businessRemark(String sourceName, String clientName, BigDecimal projectProgress, BigDecimal paymentProgress) {
        List<String> parts = new ArrayList<>();
        parts.add("飞书项目统计表导入");
        parts.add("来源：" + sourceName);
        if (clientName != null && !clientName.isBlank()) {
            parts.add("合同甲方：" + clientName.trim());
        }
        if (projectProgress != null) {
            parts.add("项目进度：" + projectProgress.stripTrailingZeros().toPlainString() + "%");
        }
        if (paymentProgress != null) {
            parts.add("回款进度：" + paymentProgress.stripTrailingZeros().toPlainString() + "%");
        }
        String remark = String.join("；", parts);
        return remark.length() > 1000 ? remark.substring(0, 1000) : remark;
    }

    private List<String> changes(ProfileRow current, ProjectBusinessProfileUpdateRequest next) {
        List<String> changes = new ArrayList<>();
        if (current == null) {
            changes.add("创建项目属性");
            return changes;
        }
        addChange(changes, "合同甲方", current.contractClientName(), next.contractClientName());
        addChange(changes, "预算", current.budgetAmount(), next.budgetAmount());
        addChange(changes, "合同金额", current.contractAmount(), next.contractAmount());
        addChange(changes, "已回款", current.receivedAmount(), next.receivedAmount());
        addChange(changes, "项目进度", current.projectProgressPercent(), next.projectProgressPercent());
        addChange(changes, "飞书回款进度", current.sourcePaymentProgressPercent(), next.sourcePaymentProgressPercent());
        addChange(changes, "回款状态", current.paymentStatus(), next.paymentStatus());
        addChange(changes, "预计回款日期", current.expectedPaymentDate(), next.expectedPaymentDate());
        addChange(changes, "计划交付日期", current.plannedDeliveryDate(), next.plannedDeliveryDate());
        addChange(changes, "币种", current.currencyCode(), next.currencyCode());
        addChange(changes, "备注", current.businessRemark(), next.businessRemark());
        addChange(changes, "阶段回款明细", current.stagePaymentSummaryJson(), next.stagePaymentSummaryJson());
        addChange(changes, "飞书记录ID", current.feishuRecordId(), next.feishuRecordId());
        return changes;
    }

    private void addChange(List<String> changes, String label, BigDecimal before, BigDecimal after) {
        if (before == null && after == null) {
            return;
        }
        if (before == null || after == null || before.compareTo(after) != 0) {
            changes.add(label);
        }
    }

    private void addChange(List<String> changes, String label, Object before, Object after) {
        if (before == null && after == null) {
            return;
        }
        if (before == null || after == null || !before.equals(after)) {
            changes.add(label);
        }
    }

    private List<List<String>> parseCsv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < normalized.length() && normalized.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                row.add(cell.toString().trim());
                cell.setLength(0);
            } else if (ch == '\n') {
                row.add(cell.toString().trim());
                rows.add(row);
                row = new ArrayList<>();
                cell.setLength(0);
            } else {
                cell.append(ch);
            }
        }
        row.add(cell.toString().trim());
        rows.add(row);
        return rows;
    }

    private ProjectBusinessProfileResponse response(
        ProjectCore project,
        ProfileRow profile,
        ProjectMembersSummaryResponse membersSummary,
        boolean editable,
        boolean financialVisible
    ) {
        BigDecimal receivedAmount = financialVisible && profile != null ? profile.receivedAmount() : null;
        BigDecimal contractAmount = financialVisible && profile != null ? profile.contractAmount() : null;
        return new ProjectBusinessProfileResponse(
            project.projectId(),
            project.projectCode(),
            project.projectName(),
            financialVisible && profile != null ? profile.budgetAmount() : null,
            contractAmount,
            receivedAmount,
            financialVisible ? paymentProgressPercent(receivedAmount, contractAmount) : null,
            financialVisible && profile != null ? profile.contractClientName() : null,
            profile == null ? null : profile.projectProgressPercent(),
            financialVisible && profile != null ? profile.sourcePaymentProgressPercent() : null,
            financialVisible && profile != null ? profile.paymentStatus() : "UNSET",
            financialVisible && profile != null ? profile.expectedPaymentDate() : null,
            profile == null ? null : profile.plannedStartDate(),
            profile == null ? null : profile.plannedDeliveryDate(),
            profile == null ? null : profile.actualDeliveryDate(),
            profile == null ? "CNY" : profile.currencyCode(),
            financialVisible && profile != null ? profile.businessRemark() : null,
            financialVisible && profile != null ? profile.stagePaymentSummaryJson() : null,
            financialVisible && profile != null ? profile.feishuRecordId() : null,
            financialVisible && profile != null ? profile.feishuLastModifiedAt() : null,
            profile == null ? "PLATFORM" : profile.profileSource(),
            profile == null ? null : profile.lastSyncDirection(),
            profile == null ? null : profile.lastSyncedAt(),
            membersSummary,
            editable,
            financialVisible,
            profile == null ? 0L : profile.rowVersion()
        );
    }

    private ProjectCore requireActiveProject(Long projectId) {
        if (projectId == null) {
            throw new BusinessException("CORE_PROJECT_ID_REQUIRED", "项目ID不能为空", HttpStatus.BAD_REQUEST);
        }
        List<ProjectCore> rows = jdbcTemplate.query("""
            SELECT id, code, name
            FROM core_projects
            WHERE id = :projectId
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new ProjectCore(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name")
            ));
        return rows.stream().findFirst()
            .orElseThrow(() -> new BusinessException("CORE_PROJECT_NOT_FOUND", "项目不存在或已归档", HttpStatus.NOT_FOUND));
    }

    private ProfileRow findProfile(Long projectId) {
        return findProfile(projectId, false);
    }

    private ProfileRow findCurrentProfile(Long projectId) {
        return findProfile(projectId, true);
    }

    private ProfileRow findProfile(Long projectId, boolean currentRead) {
        String sql = """
            SELECT contract_client_name, budget_amount, contract_amount, received_amount,
                   project_progress_percent, source_payment_progress_percent, payment_status,
                   expected_payment_date, planned_start_date, planned_delivery_date, actual_delivery_date,
                   currency_code, business_remark, stage_payment_summary_json, feishu_record_id,
                   feishu_last_modified_at, profile_source, last_sync_direction, last_synced_at,
                   row_version
            FROM core_project_business_profiles
            WHERE project_id = :projectId
              AND deleted = 0
            LIMIT 1
            """ + (currentRead ? " FOR UPDATE" : "");
        return jdbcTemplate.query(sql, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) ->
            new ProfileRow(
                rs.getString("contract_client_name"),
                rs.getBigDecimal("budget_amount"),
                rs.getBigDecimal("contract_amount"),
                rs.getBigDecimal("received_amount"),
                rs.getBigDecimal("project_progress_percent"),
                rs.getBigDecimal("source_payment_progress_percent"),
                rs.getString("payment_status"),
                localDate(rs.getDate("expected_payment_date")),
                localDate(rs.getDate("planned_start_date")),
                localDate(rs.getDate("planned_delivery_date")),
                localDate(rs.getDate("actual_delivery_date")),
                rs.getString("currency_code"),
                rs.getString("business_remark"),
                rs.getString("stage_payment_summary_json"),
                rs.getString("feishu_record_id"),
                localDateTime(rs.getTimestamp("feishu_last_modified_at")),
                rs.getString("profile_source"),
                rs.getString("last_sync_direction"),
                localDateTime(rs.getTimestamp("last_synced_at")),
                rs.getLong("row_version")
            )
        ).stream().findFirst().orElse(null);
    }

    private boolean hasPaymentStageLedger(Long projectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM core_project_payment_stages
            WHERE project_id = :projectId
              AND deleted = 0
            """, new MapSqlParameterSource("projectId", projectId), Integer.class);
        return count != null && count > 0;
    }

    private NormalizedProfile preserveAndValidateStageDerivedFields(
        ProjectBusinessProfileUpdateRequest request,
        NormalizedProfile normalized,
        ProfileRow current
    ) {
        if (current == null) {
            throw derivedFieldReadOnly();
        }
        boolean receivedChanged = request.receivedAmount() != null
            && !sameDecimal(normalized.receivedAmount(), current.receivedAmount());
        boolean progressChanged = request.sourcePaymentProgressPercent() != null
            && !sameDecimal(normalized.sourcePaymentProgressPercent(), current.sourcePaymentProgressPercent());
        boolean statusChanged = request.paymentStatus() != null
            && !request.paymentStatus().isBlank()
            && !Objects.equals(normalized.paymentStatus(), current.paymentStatus());
        boolean stageProjectionChanged = request.stagePaymentSummaryJson() != null
            && !Objects.equals(normalized.stagePaymentSummaryJson(), current.stagePaymentSummaryJson());
        if (receivedChanged || progressChanged || statusChanged || stageProjectionChanged) {
            throw derivedFieldReadOnly();
        }
        return new NormalizedProfile(
            normalized.contractClientName(),
            normalized.budgetAmount(),
            normalized.contractAmount(),
            current.receivedAmount(),
            normalized.projectProgressPercent(),
            current.sourcePaymentProgressPercent(),
            current.paymentStatus(),
            normalized.expectedPaymentDate(),
            normalized.plannedStartDate(),
            normalized.plannedDeliveryDate(),
            normalized.actualDeliveryDate(),
            normalized.currencyCode(),
            normalized.businessRemark(),
            current.stagePaymentSummaryJson(),
            normalized.feishuRecordId()
        );
    }

    private static boolean sameDecimal(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    private static BusinessException derivedFieldReadOnly() {
        return new BusinessException(
            "PROJECT_CONTRACT_DERIVED_FIELD_READ_ONLY",
            "该项目已启用六阶段回款台账，已回款和总体进度只能在合同额菜单中维护",
            HttpStatus.CONFLICT
        );
    }

    private void requireProjectReadable(Long userId, Long projectId) {
        if (isSuperAdmin(userId) || hasProjectRole(userId, projectId, null)) {
            return;
        }
        throw new BusinessException("PROJECT_ACCESS_DENIED", "当前账号无项目权限", HttpStatus.FORBIDDEN);
    }

    private void requireProjectEditable(Long userId, Long projectId) {
        if (canEditProject(userId, projectId)) {
            return;
        }
        throw new BusinessException("PROJECT_BUSINESS_PROFILE_EDIT_FORBIDDEN",
            "只有项目管理员可以维护项目经营信息", HttpStatus.FORBIDDEN);
    }

    private boolean canEditProject(Long userId, Long projectId) {
        return isSuperAdmin(userId)
            || hasProjectRole(userId, projectId, "PROJECT_OWNER")
            || hasProjectRole(userId, projectId, "PROJECT_ADMIN");
    }

    private boolean hasProjectRole(Long userId, Long projectId, String roleCode) {
        if (userId == null || projectId == null) {
            return false;
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectId", projectId)
            .addValue("roleCode", roleCode);
        String roleFilter = roleCode == null ? "" : " AND r.code = :roleCode";
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM core_user_project_roles upr
            JOIN core_roles r ON r.id = upr.role_id AND r.deleted = 0
            WHERE upr.user_id = :userId
              AND upr.project_id = :projectId
              AND upr.deleted = 0
            """ + roleFilter, params, Integer.class);
        return count != null && count > 0;
    }

    private boolean isSuperAdmin(Long userId) {
        return systemRoles.isSuperAdmin(userId);
    }

    private NormalizedProfile normalize(ProjectBusinessProfileUpdateRequest request) {
        if (request == null) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_REQUEST_REQUIRED",
                "项目经营信息不能为空", HttpStatus.BAD_REQUEST);
        }
        BigDecimal budgetAmount = normalizeAmount(request.budgetAmount(), "预算金额不能为负数");
        BigDecimal contractAmount = normalizeAmount(request.contractAmount(), "合同金额不能为负数");
        BigDecimal receivedAmount = normalizeAmount(request.receivedAmount(), "已回款金额不能为负数");
        BigDecimal projectProgressPercent = normalizePercent(request.projectProgressPercent(), "项目进度只能在 0-100 之间");
        BigDecimal sourcePaymentProgressPercent = normalizePercent(request.sourcePaymentProgressPercent(), "飞书回款进度只能在 0-100 之间");
        if (contractAmount != null && receivedAmount != null && receivedAmount.compareTo(contractAmount) > 0) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_RECEIVED_EXCEEDS_CONTRACT",
                "已回款金额不能大于合同金额", HttpStatus.BAD_REQUEST);
        }
        String paymentStatus = normalizePaymentStatus(request.paymentStatus());
        String currencyCode = normalizeCurrency(request.currencyCode());
        String businessRemark = normalizeRemark(request.businessRemark());
        String contractClientName = normalizeShortText(request.contractClientName(), 255, "合同甲方不能超过 255 个字符");
        String stagePaymentSummaryJson = normalizeLongText(request.stagePaymentSummaryJson(), 4000, "阶段回款明细不能超过 4000 个字符");
        String feishuRecordId = normalizeShortText(request.feishuRecordId(), 128, "飞书记录ID不能超过 128 个字符");
        return new NormalizedProfile(
            contractClientName,
            budgetAmount,
            contractAmount,
            receivedAmount,
            projectProgressPercent,
            sourcePaymentProgressPercent,
            paymentStatus,
            request.expectedPaymentDate(),
            request.plannedStartDate(),
            request.plannedDeliveryDate(),
            request.actualDeliveryDate(),
            currencyCode,
            businessRemark,
            stagePaymentSummaryJson,
            feishuRecordId
        );
    }

    private long requireExpectedVersion(ProjectBusinessProfileUpdateRequest request) {
        if (request.expectedVersion() == null) {
            throw new BusinessException(
                "PROJECT_BUSINESS_PROFILE_EXPECTED_VERSION_REQUIRED",
                "更新经营数据必须提供 expectedVersion",
                HttpStatus.BAD_REQUEST
            );
        }
        if (request.expectedVersion() < 0L) {
            throw new BusinessException(
                "PROJECT_BUSINESS_PROFILE_EXPECTED_VERSION_INVALID",
                "expectedVersion 不能为负数",
                HttpStatus.BAD_REQUEST
            );
        }
        return request.expectedVersion();
    }

    private BigDecimal normalizeAmount(BigDecimal value, String message) {
        if (value == null) {
            return null;
        }
        if (value.compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_AMOUNT_INVALID", message, HttpStatus.BAD_REQUEST);
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private String normalizePaymentStatus(String value) {
        if (value == null || value.isBlank()) {
            return "UNSET";
        }
        String normalized = value.trim().toUpperCase();
        if (!PAYMENT_STATUSES.contains(normalized)) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_PAYMENT_STATUS_INVALID",
                "回款状态只能是 UNSET / NOT_STARTED / PARTIAL / COMPLETED / OVERDUE", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeCurrency(String value) {
        if (value == null || value.isBlank()) {
            return "CNY";
        }
        String normalized = value.trim().toUpperCase();
        if (normalized.length() > 16) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_CURRENCY_TOO_LONG",
                "币种代码不能超过 16 个字符", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeRemark(String value) {
        return normalizeLongText(value, 1000, "经营备注不能超过 1000 个字符");
    }

    private String normalizeLongText(String value, int limit, String message) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.length() > limit) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_TEXT_TOO_LONG",
                message, HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeShortText(String value, int limit, String message) {
        return normalizeLongText(value, limit, message);
    }

    private BigDecimal normalizePercent(BigDecimal value, String message) {
        if (value == null) {
            return null;
        }
        if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new BusinessException("PROJECT_BUSINESS_PROFILE_PERCENT_INVALID", message, HttpStatus.BAD_REQUEST);
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal paymentProgressPercent(BigDecimal receivedAmount, BigDecimal contractAmount) {
        if (receivedAmount == null || contractAmount == null || contractAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return receivedAmount
            .multiply(BigDecimal.valueOf(100))
            .divide(contractAmount, 2, RoundingMode.HALF_UP);
    }

    private LocalDate localDate(java.sql.Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private LocalDateTime localDateTime(java.sql.Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private Map<String, Object> auditDetails(ProfileRow before, ProfileRow after) {
        Map<String, Object> details = new LinkedHashMap<>(auditSnapshot(after));
        details.put("before", auditSnapshot(before));
        details.put("after", auditSnapshot(after));
        details.put("businessRemarkChanged", !Objects.equals(
            before == null ? null : before.businessRemark(),
            after == null ? null : after.businessRemark()
        ));
        details.put("businessRemarkLength", after == null || after.businessRemark() == null
            ? 0 : after.businessRemark().length());
        details.put("previousRowVersion", before == null ? null : before.rowVersion());
        details.put("rowVersion", after == null ? null : after.rowVersion());
        return details;
    }

    private Map<String, Object> auditSnapshot(ProfileRow profile) {
        if (profile == null) {
            return Map.of();
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("contractClientName", profile.contractClientName());
        snapshot.put("budgetAmount", profile.budgetAmount());
        snapshot.put("contractAmount", profile.contractAmount());
        snapshot.put("receivedAmount", profile.receivedAmount());
        snapshot.put("projectProgressPercent", profile.projectProgressPercent());
        snapshot.put("sourcePaymentProgressPercent", profile.sourcePaymentProgressPercent());
        snapshot.put("paymentStatus", profile.paymentStatus());
        snapshot.put("expectedPaymentDate", profile.expectedPaymentDate());
        snapshot.put("plannedStartDate", profile.plannedStartDate());
        snapshot.put("plannedDeliveryDate", profile.plannedDeliveryDate());
        snapshot.put("actualDeliveryDate", profile.actualDeliveryDate());
        snapshot.put("currencyCode", profile.currencyCode());
        snapshot.put("profileSource", profile.profileSource());
        snapshot.put("rowVersion", profile.rowVersion());
        return snapshot;
    }

    private record ProjectCore(Long projectId, String projectCode, String projectName) {
    }

    private record FeishuBindingProject(String feishuRecordId, ProjectCore project) {
    }

    private record ProfileRow(
        String contractClientName,
        BigDecimal budgetAmount,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal projectProgressPercent,
        BigDecimal sourcePaymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        LocalDate plannedStartDate,
        LocalDate plannedDeliveryDate,
        LocalDate actualDeliveryDate,
        String currencyCode,
        String businessRemark,
        String stagePaymentSummaryJson,
        String feishuRecordId,
        LocalDateTime feishuLastModifiedAt,
        String profileSource,
        String lastSyncDirection,
        LocalDateTime lastSyncedAt,
        long rowVersion
    ) {
    }

    private record NormalizedProfile(
        String contractClientName,
        BigDecimal budgetAmount,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal projectProgressPercent,
        BigDecimal sourcePaymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        LocalDate plannedStartDate,
        LocalDate plannedDeliveryDate,
        LocalDate actualDeliveryDate,
        String currencyCode,
        String businessRemark,
        String stagePaymentSummaryJson,
        String feishuRecordId
    ) {
    }

    private record ImportCandidate(
        ProjectBusinessProfileUpdateRequest request,
        ProjectBusinessProfileImportRowPreview preview
    ) {
    }
}
