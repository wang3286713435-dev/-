package com.zhuoyu.delivery.datasteward.project.application;

import com.zhuoyu.delivery.datasteward.nas.metadata.NasManagedProjectWriteGuard;
import org.springframework.beans.factory.annotation.Autowired;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncHealthResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuBindingListResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuBindingRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuBindingResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuBindingRow;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuWritebackResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuWritebackRow;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportRowPreview;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfilePaymentRiskReminder;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableClient;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableClient.FeishuBitableReadResult;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableClient.FeishuBitableRecord;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectBusinessProfileFeishuSyncApplicationService {

    private static final String SOURCE_NAME = "FEISHU_BITABLE_API";

    private NasManagedProjectWriteGuard nasMetadataGuard;
    @Autowired
    void configureNasMetadataGuard(NasManagedProjectWriteGuard guard) {
        this.nasMetadataGuard = guard;
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final FeishuBitableProperties properties;
    private final FeishuBitableClient feishuBitableClient;
    private final ProjectBusinessProfileApplicationService importService;
    private final SystemRoleApplicationService systemRoles;

    public ProjectBusinessProfileFeishuSyncApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        FeishuBitableProperties properties,
        FeishuBitableClient feishuBitableClient,
        ProjectBusinessProfileApplicationService importService,
        SystemRoleApplicationService systemRoles
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.feishuBitableClient = feishuBitableClient;
        this.importService = importService;
        this.systemRoles = systemRoles;
    }

    public ProjectBusinessProfileFeishuSyncHealthResponse health(Long userId) {
        requireSuperAdmin(userId);
        boolean appCredentialConfigured = hasText(properties.getAppId()) && hasText(properties.getAppSecret());
        boolean bitableAppConfigured = hasText(properties.getAppToken());
        boolean tableIdConfigured = hasText(properties.getTableId());
        boolean viewIdConfigured = hasText(properties.getViewId());
        boolean configured = properties.configured();
        String status = configured ? "READY" : (properties.isEnabled() ? "NOT_CONFIGURED" : "DISABLED");
        String reason = configured ? "" : unavailableReason(appCredentialConfigured, bitableAppConfigured, tableIdConfigured);
        return new ProjectBusinessProfileFeishuSyncHealthResponse(
            properties.isEnabled(),
            configured,
            status,
            safeBaseUrl(properties.getBaseUrl()),
            appCredentialConfigured,
            bitableAppConfigured,
            tableIdConfigured,
            viewIdConfigured,
            properties.getPageSize(),
            properties.getMaxRecords(),
            reason
        );
    }

    public ProjectBusinessProfileFeishuSyncResponse preview(Long userId, ProjectBusinessProfileFeishuSyncRequest request) {
        requireSuperAdmin(userId);
        FeishuBitableReadResult readResult = readFeishu(request);
        ProjectBusinessProfileImportResponse preview = importService.previewBusinessProfileImport(
            userId,
            new ProjectBusinessProfileImportRequest(SOURCE_NAME, toCsv(readResult.records()), false)
        );
        return new ProjectBusinessProfileFeishuSyncResponse(
            SOURCE_NAME,
            false,
            true,
            readResult.recordCount(),
            maxRecords(request),
            preview
        );
    }

    public ProjectBusinessProfileFeishuSyncResponse apply(Long userId, ProjectBusinessProfileFeishuSyncRequest request) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("FEISHU_BITABLE_SYNC_NOT_CONFIRMED",
                "从飞书同步项目属性前需要先确认", HttpStatus.BAD_REQUEST);
        }
        FeishuBitableReadResult readResult = readFeishu(request);
        ProjectBusinessProfileImportResponse applied = importService.applyBusinessProfileImport(
            userId,
            new ProjectBusinessProfileImportRequest(SOURCE_NAME, toCsv(readResult.records()), true)
        );
        return new ProjectBusinessProfileFeishuSyncResponse(
            SOURCE_NAME,
            true,
            true,
            readResult.recordCount(),
            maxRecords(request),
            applied
        );
    }

    public ProjectBusinessProfileFeishuBindingListResponse bindings(Long userId, ProjectBusinessProfileFeishuSyncRequest request) {
        requireSuperAdmin(userId);
        FeishuBitableReadResult readResult = readFeishu(request);
        ProjectBusinessProfileImportResponse preview = importService.previewBusinessProfileImport(
            userId,
            new ProjectBusinessProfileImportRequest(SOURCE_NAME, toCsv(readResult.records()), false)
        );
        Map<String, BindingProject> bindings = activeBindingsByRecordId();
        List<ProjectBusinessProfileFeishuBindingRow> rows = new ArrayList<>();
        for (ProjectBusinessProfileImportRowPreview row : preview.rows()) {
            BindingProject binding = bindings.get(row.feishuRecordId());
            rows.add(new ProjectBusinessProfileFeishuBindingRow(
                row.feishuRecordId(),
                row.projectCode(),
                row.projectName(),
                binding == null ? null : binding.projectId(),
                binding == null ? null : binding.projectCode(),
                binding == null ? null : binding.projectName(),
                binding == null ? "UNBOUND" : "BOUND",
                row.matchStatus(),
                row.action(),
                row.errorCode(),
                row.errorMessage()
            ));
        }
        return new ProjectBusinessProfileFeishuBindingListResponse(
            SOURCE_NAME,
            true,
            readResult.recordCount(),
            maxRecords(request),
            rows
        );
    }

    public ProjectBusinessProfileFeishuSyncResponse previewBoundSync(
        Long userId,
        ProjectBusinessProfileFeishuSyncRequest request
    ) {
        requireSuperAdmin(userId);
        return buildBoundSync(userId, request, false);
    }

    public ProjectBusinessProfileFeishuSyncResponse syncBound(
        Long userId,
        ProjectBusinessProfileFeishuSyncRequest request
    ) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("FEISHU_BITABLE_BOUND_SYNC_NOT_CONFIRMED",
                "同步已绑定飞书项目属性前需要先确认", HttpStatus.BAD_REQUEST);
        }
        return buildBoundSync(userId, request, true);
    }

    public ProjectBusinessProfileFeishuWritebackResponse previewBoundWriteback(
        Long userId,
        ProjectBusinessProfileFeishuSyncRequest request
    ) {
        requireSuperAdmin(userId);
        return buildBoundWriteback(userId, request, false);
    }

    @Transactional
    public ProjectBusinessProfileFeishuWritebackResponse pushBoundWriteback(
        Long userId,
        ProjectBusinessProfileFeishuSyncRequest request
    ) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("FEISHU_BITABLE_WRITEBACK_NOT_CONFIRMED",
                "回填平台项目属性到飞书前需要先确认", HttpStatus.BAD_REQUEST);
        }
        return buildBoundWriteback(userId, request, true);
    }

    public List<ProjectBusinessProfilePaymentRiskReminder> paymentRisks(Long userId) {
        requireSuperAdmin(userId);
        return profilesWithBindings().stream()
            .map(this::paymentRiskReminder)
            .filter(reminder -> reminder != null && !"NONE".equals(reminder.riskLevel()))
            .toList();
    }

    @Transactional
    public ProjectBusinessProfileFeishuBindingResponse bind(
        Long userId,
        ProjectBusinessProfileFeishuBindingRequest request
    ) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("FEISHU_BITABLE_BIND_NOT_CONFIRMED",
                "绑定飞书项目和平台项目前需要先确认", HttpStatus.BAD_REQUEST);
        }
        String recordId = requireRecordId(request.feishuRecordId());
        Long projectId = request.projectId();
        if (projectId == null) {
            throw new BusinessException("FEISHU_BITABLE_BIND_PROJECT_MISSING",
                "请选择要绑定的平台项目", HttpStatus.BAD_REQUEST);
        }
        BindingProject project = requireActiveProject(projectId);
        MapSqlParameterSource params = baseBindingParams(recordId)
            .addValue("projectId", project.projectId())
            .addValue("operatorId", userId);
        jdbcTemplate.update("""
            UPDATE core_project_feishu_sync_bindings
            SET deleted = 1,
                delete_token = id,
                sync_status = 'REPLACED',
                updated_by = :operatorId
            WHERE deleted = 0
              AND (project_id = :projectId
                   OR (feishu_app_token = :appToken
                       AND feishu_table_id = :tableId
                       AND feishu_record_id = :recordId))
            """, params);
        jdbcTemplate.update("""
            INSERT INTO core_project_feishu_sync_bindings (
                project_id, feishu_app_token, feishu_table_id, feishu_view_id, feishu_record_id,
                sync_direction, sync_status, created_by, updated_by
            ) VALUES (
                :projectId, :appToken, :tableId, :viewId, :recordId,
                'FEISHU_TO_PLATFORM', 'BOUND', :operatorId, :operatorId
            )
            """, params);
        recordEvent(project.projectId(), recordId, "BIND", "SUCCESS", userId, null, null);
        return new ProjectBusinessProfileFeishuBindingResponse(
            recordId,
            project.projectId(),
            project.projectCode(),
            project.projectName(),
            "BOUND"
        );
    }

    @Transactional
    public ProjectBusinessProfileFeishuBindingResponse unbind(
        Long userId,
        ProjectBusinessProfileFeishuBindingRequest request
    ) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("FEISHU_BITABLE_UNBIND_NOT_CONFIRMED",
                "解除飞书项目绑定前需要先确认", HttpStatus.BAD_REQUEST);
        }
        String recordId = requireRecordId(request.feishuRecordId());
        BindingProject binding = activeBinding(recordId);
        if (binding == null) {
            return new ProjectBusinessProfileFeishuBindingResponse(recordId, null, null, null, "UNBOUND");
        }
        MapSqlParameterSource params = baseBindingParams(recordId)
            .addValue("operatorId", userId);
        jdbcTemplate.update("""
            UPDATE core_project_feishu_sync_bindings
            SET deleted = 1,
                delete_token = id,
                sync_status = 'UNBOUND',
                updated_by = :operatorId
            WHERE deleted = 0
              AND feishu_app_token = :appToken
              AND feishu_table_id = :tableId
              AND feishu_record_id = :recordId
            """, params);
        recordEvent(binding.projectId(), recordId, "UNBIND", "SUCCESS", userId, null, null);
        return new ProjectBusinessProfileFeishuBindingResponse(
            recordId,
            binding.projectId(),
            binding.projectCode(),
            binding.projectName(),
            "UNBOUND"
        );
    }

    private FeishuBitableReadResult readFeishu(ProjectBusinessProfileFeishuSyncRequest request) {
        if (!properties.configured()) {
            throw new BusinessException("FEISHU_BITABLE_NOT_CONFIGURED",
                "飞书多维表格同步尚未完成配置", HttpStatus.PRECONDITION_FAILED);
        }
        return feishuBitableClient.readRecords(maxRecords(request));
    }

    private ProjectBusinessProfileFeishuSyncResponse buildBoundSync(
        Long userId,
        ProjectBusinessProfileFeishuSyncRequest request,
        boolean apply
    ) {
        FeishuBitableReadResult readResult = readFeishu(request);
        Map<String, BindingProject> bindings = activeBindingsByRecordId();
        List<FeishuBitableRecord> boundRecords = readResult.records().stream()
            .filter(record -> bindings.containsKey(record.recordId()))
            .toList();
        ProjectBusinessProfileImportResponse result;
        if (boundRecords.isEmpty()) {
            result = new ProjectBusinessProfileImportResponse(
                SOURCE_NAME,
                apply,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                List.of()
            );
        } else {
            ProjectBusinessProfileImportRequest importRequest = new ProjectBusinessProfileImportRequest(
                SOURCE_NAME,
                toCsv(boundRecords),
                apply
            );
            result = apply
                ? importService.applyBusinessProfileImport(userId, importRequest)
                : importService.previewBusinessProfileImport(userId, importRequest);
        }
        return new ProjectBusinessProfileFeishuSyncResponse(
            SOURCE_NAME,
            apply,
            true,
            readResult.recordCount(),
            maxRecords(request),
            result
        );
    }

    private ProjectBusinessProfileFeishuWritebackResponse buildBoundWriteback(
        Long userId,
        ProjectBusinessProfileFeishuSyncRequest request,
        boolean apply
    ) {
        FeishuBitableReadResult readResult = readFeishu(request);
        Map<String, BindingProject> bindings = activeBindingsByRecordId();
        Map<Long, PlatformProfile> profiles = profilesWithBindingsByProjectId();
        Set<String> knownFields = new LinkedHashSet<>();
        for (FeishuBitableRecord record : readResult.records()) {
            knownFields.addAll(record.fields().keySet());
        }
        List<ProjectBusinessProfileFeishuWritebackRow> rows = new ArrayList<>();
        int changedCount = 0;
        int appliedCount = 0;
        int failedCount = 0;
        for (FeishuBitableRecord record : readResult.records()) {
            BindingProject binding = bindings.get(record.recordId());
            if (binding == null) {
                continue;
            }
            PlatformProfile profile = profiles.get(binding.projectId());
            if (profile == null) {
                rows.add(new ProjectBusinessProfileFeishuWritebackRow(
                    binding.projectId(), binding.projectCode(), binding.projectName(), record.recordId(),
                    "SKIP", List.of(), null, null, null,
                    "PROJECT_BUSINESS_PROFILE_MISSING", "平台项目还没有经营属性，不能回填飞书"
                ));
                continue;
            }
            ProjectBusinessProfilePaymentRiskReminder reminder = paymentRiskReminder(profile);
            Map<String, Object> fields = buildWritebackFields(profile, record, knownFields, reminder);
            List<String> changes = new ArrayList<>(fields.keySet());
            if (changes.isEmpty()) {
                rows.add(writebackRow(profile, record.recordId(), "UNCHANGED", changes, reminder, null, null));
                continue;
            }
            changedCount++;
            if (!apply) {
                rows.add(writebackRow(profile, record.recordId(), "UPDATE", changes, reminder, null, null));
                continue;
            }
            try {
                if (nasMetadataGuard != null) {
                    nasMetadataGuard.requireExternalWriteAllowed(profile.projectId());
                }
                feishuBitableClient.updateRecord(record.recordId(), fields);
                markWritebackSuccess(profile, record.recordId(), userId, changes);
                recordEvent(profile.projectId(), record.recordId(), "WRITEBACK", "SUCCESS",
                    "PLATFORM_TO_FEISHU", userId, toJsonList(changes), null, null);
                appliedCount++;
                rows.add(writebackRow(profile, record.recordId(), "UPDATED", changes, reminder, null, null));
            } catch (BusinessException ex) {
                failedCount++;
                markWritebackFailure(profile, record.recordId(), userId, ex.getCode(), ex.getMessage());
                recordEvent(profile.projectId(), record.recordId(), "WRITEBACK", "FAILED",
                    "PLATFORM_TO_FEISHU", userId, toJsonList(changes), ex.getCode(), ex.getMessage());
                rows.add(writebackRow(profile, record.recordId(), "FAILED", changes, reminder, ex.getCode(), ex.getMessage()));
            }
        }
        List<ProjectBusinessProfilePaymentRiskReminder> reminders = profiles.values().stream()
            .map(this::paymentRiskReminder)
            .filter(reminder -> reminder != null && !"NONE".equals(reminder.riskLevel()))
            .toList();
        return new ProjectBusinessProfileFeishuWritebackResponse(
            SOURCE_NAME,
            apply,
            true,
            readResult.recordCount(),
            maxRecords(request),
            rows.size(),
            changedCount,
            appliedCount,
            failedCount,
            rows,
            reminders
        );
    }

    private Map<String, Object> buildWritebackFields(
        PlatformProfile profile,
        FeishuBitableRecord record,
        Set<String> knownFields,
        ProjectBusinessProfilePaymentRiskReminder reminder
    ) {
        Map<String, Object> fields = new LinkedHashMap<>();
        Set<String> existingFields = knownFields == null || knownFields.isEmpty() ? record.fields().keySet() : knownFields;
        putIfChanged(fields, existingFields, record, "项目编号", profile.projectCode());
        putIfChanged(fields, existingFields, record, "项目名称", profile.projectName());
        putIfChanged(fields, existingFields, record, "合同甲方", profile.contractClientName());
        putIfChanged(fields, existingFields, record, "合同总额", profile.contractAmount());
        putIfChanged(fields, existingFields, record, "币种", profile.currencyCode());
        putIfChanged(fields, existingFields, record, "项目进度", profile.projectProgressPercent());
        putIfChanged(fields, existingFields, record, "回款进度", profile.paymentProgressPercent());
        putIfChanged(fields, existingFields, record, "已回款", profile.receivedAmount());
        putIfChanged(fields, existingFields, record, "回款状态", paymentStatusLabel(profile.paymentStatus()));
        putIfChanged(fields, existingFields, record, "预计回款日期", dateText(profile.expectedPaymentDate()));
        putIfChanged(fields, existingFields, record, "计划交付日期", dateText(profile.plannedDeliveryDate()));
        putIfChanged(fields, existingFields, record, "风险提示",
            reminder == null || "NONE".equals(reminder.riskLevel()) ? "" : reminder.reminderMessage());
        putIfChanged(fields, existingFields, record, "催款提醒",
            reminder == null || "NONE".equals(reminder.riskLevel()) ? "" : reminder.notificationPlaceholder());
        return fields;
    }

    private void putIfChanged(
        Map<String, Object> fields,
        Set<String> existingFields,
        FeishuBitableRecord record,
        String fieldName,
        Object value
    ) {
        if (!existingFields.contains(fieldName) || value == null) {
            return;
        }
        String nextText = value instanceof BigDecimal decimal
            ? decimal.stripTrailingZeros().toPlainString()
            : String.valueOf(value).trim();
        String currentText = record.fields().getOrDefault(fieldName, "").trim();
        if (!currentText.equals(nextText)) {
            fields.put(fieldName, value);
        }
    }

    private ProjectBusinessProfileFeishuWritebackRow writebackRow(
        PlatformProfile profile,
        String recordId,
        String action,
        List<String> changes,
        ProjectBusinessProfilePaymentRiskReminder reminder,
        String errorCode,
        String errorMessage
    ) {
        return new ProjectBusinessProfileFeishuWritebackRow(
            profile.projectId(),
            profile.projectCode(),
            profile.projectName(),
            recordId,
            action,
            changes,
            reminder == null ? null : reminder.riskLevel(),
            reminder == null ? null : reminder.reminderMessage(),
            reminder == null ? null : reminder.notificationPlaceholder(),
            errorCode,
            errorMessage
        );
    }

    private void markWritebackSuccess(PlatformProfile profile, String recordId, Long userId, List<String> changes) {
        jdbcTemplate.update("""
            UPDATE core_project_business_profiles
            SET feishu_record_id = :recordId,
                profile_source = 'PLATFORM',
                last_sync_direction = 'PLATFORM_TO_FEISHU',
                last_synced_at = CURRENT_TIMESTAMP,
                updated_by = :operatorId
            WHERE project_id = :projectId
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("recordId", recordId)
            .addValue("operatorId", userId)
            .addValue("projectId", profile.projectId()));
        jdbcTemplate.update("""
            UPDATE core_project_feishu_sync_bindings
            SET sync_direction = 'BIDIRECTIONAL',
                sync_status = 'BOUND',
                last_synced_at = CURRENT_TIMESTAMP,
                last_error = NULL,
                field_hash = :fieldHash,
                updated_by = :operatorId
            WHERE deleted = 0
              AND feishu_app_token = :appToken
              AND feishu_table_id = :tableId
              AND feishu_record_id = :recordId
            """, baseBindingParams(recordId)
            .addValue("fieldHash", String.join(",", changes))
            .addValue("operatorId", userId));
    }

    private void markWritebackFailure(
        PlatformProfile profile,
        String recordId,
        Long userId,
        String errorCode,
        String errorMessage
    ) {
        jdbcTemplate.update("""
            UPDATE core_project_feishu_sync_bindings
            SET sync_status = 'WRITEBACK_FAILED',
                last_error = :lastError,
                updated_by = :operatorId
            WHERE deleted = 0
              AND feishu_app_token = :appToken
              AND feishu_table_id = :tableId
              AND feishu_record_id = :recordId
            """, baseBindingParams(recordId)
            .addValue("lastError", sanitizeError(errorCode, errorMessage))
            .addValue("operatorId", userId));
    }

    private Map<Long, PlatformProfile> profilesWithBindingsByProjectId() {
        List<PlatformProfile> rows = profilesWithBindings();
        Map<Long, PlatformProfile> result = new HashMap<>();
        for (PlatformProfile row : rows) {
            result.put(row.projectId(), row);
        }
        return result;
    }

    private List<PlatformProfile> profilesWithBindings() {
        return jdbcTemplate.query("""
            SELECT p.id, p.code, p.name,
                   bp.contract_client_name, bp.contract_amount, bp.received_amount,
                   bp.project_progress_percent, bp.source_payment_progress_percent, bp.payment_status,
                   bp.expected_payment_date, bp.planned_delivery_date, bp.currency_code,
                   bp.business_remark, bp.stage_payment_summary_json, b.feishu_record_id
            FROM core_project_feishu_sync_bindings b
            JOIN core_projects p ON p.id = b.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            LEFT JOIN core_project_business_profiles bp ON bp.project_id = p.id AND bp.deleted = 0
            WHERE b.deleted = 0
              AND b.sync_status IN ('BOUND', 'WRITEBACK_FAILED')
              AND b.feishu_app_token = :appToken
              AND b.feishu_table_id = :tableId
            """, baseBindingParams(""), (rs, rowNum) -> new PlatformProfile(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("contract_client_name"),
            rs.getBigDecimal("contract_amount"),
            rs.getBigDecimal("received_amount"),
            rs.getBigDecimal("project_progress_percent"),
            rs.getBigDecimal("source_payment_progress_percent"),
            rs.getString("payment_status"),
            localDate(rs.getDate("expected_payment_date")),
            localDate(rs.getDate("planned_delivery_date")),
            rs.getString("currency_code"),
            rs.getString("business_remark"),
            rs.getString("stage_payment_summary_json"),
            rs.getString("feishu_record_id")
        ));
    }

    private ProjectBusinessProfilePaymentRiskReminder paymentRiskReminder(PlatformProfile profile) {
        if (profile == null || profile.expectedPaymentDate() == null || isPaymentCompleted(profile)) {
            return null;
        }
        long days = ChronoUnit.DAYS.between(LocalDate.now(), profile.expectedPaymentDate());
        String level;
        String message;
        if (days < 0) {
            level = "OVERDUE";
            message = "回款日期已逾期 " + Math.abs(days) + " 天，请项目管理员尽快跟进催款。";
        } else if (days <= 14) {
            level = "DUE_SOON";
            message = "回款日期还有 " + days + " 天到期，请项目管理员提前跟进催款。";
        } else {
            return null;
        }
        return new ProjectBusinessProfilePaymentRiskReminder(
            profile.projectId(),
            profile.projectCode(),
            profile.projectName(),
            profile.expectedPaymentDate(),
            Math.toIntExact(days),
            profile.contractAmount(),
            profile.receivedAmount(),
            profile.paymentProgressPercent(),
            profile.paymentStatus(),
            level,
            message,
            "通知中心：回款临期或逾期时会自动提醒项目管理员。"
        );
    }

    private boolean isPaymentCompleted(PlatformProfile profile) {
        if ("COMPLETED".equalsIgnoreCase(profile.paymentStatus())) {
            return true;
        }
        BigDecimal progress = profile.paymentProgressPercent();
        return progress != null && progress.compareTo(BigDecimal.valueOf(100)) >= 0;
    }

    private BigDecimal paymentProgressPercent(BigDecimal receivedAmount, BigDecimal contractAmount) {
        if (receivedAmount == null || contractAmount == null || contractAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return receivedAmount
            .multiply(BigDecimal.valueOf(100))
            .divide(contractAmount, 2, RoundingMode.HALF_UP);
    }

    private String paymentStatusLabel(String status) {
        if ("NOT_STARTED".equalsIgnoreCase(status)) {
            return "未回款";
        }
        if ("PARTIAL".equalsIgnoreCase(status)) {
            return "部分回款";
        }
        if ("COMPLETED".equalsIgnoreCase(status)) {
            return "已回款完成";
        }
        if ("OVERDUE".equalsIgnoreCase(status)) {
            return "回款逾期";
        }
        return "未设置";
    }

    private LocalDate localDate(java.sql.Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private String dateText(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private String sanitizeError(String errorCode, String errorMessage) {
        String text = (errorCode == null ? "" : errorCode) + " " + (errorMessage == null ? "" : errorMessage);
        String sanitized = text
            .replaceAll("(?i)app_secret=[^\\s&]+", "app_secret=***")
            .replaceAll("(?i)token=[^\\s&]+", "token=***")
            .trim();
        return sanitized.length() > 900 ? sanitized.substring(0, 900) : sanitized;
    }

    private String toJsonList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        return "[" + values.stream()
            .map(value -> "\"" + (value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"")) + "\"")
            .reduce((left, right) -> left + "," + right)
            .orElse("") + "]";
    }

    private BindingProject requireActiveProject(Long projectId) {
        List<BindingProject> rows = jdbcTemplate.query("""
            SELECT id, code, name
            FROM core_projects
            WHERE id = :projectId
              AND deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            LIMIT 1
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) -> new BindingProject(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name")
        ));
        if (rows.isEmpty()) {
            throw new BusinessException("FEISHU_BITABLE_BIND_PROJECT_NOT_FOUND",
                "平台项目不存在或已归档，不能绑定飞书项目", HttpStatus.BAD_REQUEST);
        }
        return rows.getFirst();
    }

    private BindingProject activeBinding(String recordId) {
        MapSqlParameterSource params = baseBindingParams(recordId);
        List<BindingProject> rows = jdbcTemplate.query("""
            SELECT p.id, p.code, p.name
            FROM core_project_feishu_sync_bindings b
            JOIN core_projects p ON p.id = b.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE b.deleted = 0
              AND b.sync_status = 'BOUND'
              AND b.feishu_app_token = :appToken
              AND b.feishu_table_id = :tableId
              AND b.feishu_record_id = :recordId
            LIMIT 1
            """, params, (rs, rowNum) -> new BindingProject(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name")
        ));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Map<String, BindingProject> activeBindingsByRecordId() {
        List<BindingRow> rows = jdbcTemplate.query("""
            SELECT b.feishu_record_id, p.id, p.code, p.name
            FROM core_project_feishu_sync_bindings b
            JOIN core_projects p ON p.id = b.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE b.deleted = 0
              AND b.sync_status = 'BOUND'
              AND b.feishu_app_token = :appToken
              AND b.feishu_table_id = :tableId
            """, baseBindingParams(""), (rs, rowNum) -> new BindingRow(
            rs.getString("feishu_record_id"),
            new BindingProject(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name")
            )
        ));
        Map<String, BindingProject> result = new HashMap<>();
        for (BindingRow row : rows) {
            result.put(row.recordId(), row.project());
        }
        return result;
    }

    private MapSqlParameterSource baseBindingParams(String recordId) {
        return new MapSqlParameterSource()
            .addValue("appToken", properties.getAppToken())
            .addValue("tableId", properties.getTableId())
            .addValue("viewId", hasText(properties.getViewId()) ? properties.getViewId() : null)
            .addValue("recordId", recordId);
    }

    private String requireRecordId(String recordId) {
        if (!hasText(recordId)) {
            throw new BusinessException("FEISHU_BITABLE_RECORD_ID_MISSING",
                "缺少飞书记录 ID，不能建立项目映射", HttpStatus.BAD_REQUEST);
        }
        return recordId.trim();
    }

    private void recordEvent(
        Long projectId,
        String recordId,
        String eventType,
        String syncStatus,
        Long userId,
        String errorCode,
        String errorMessage
    ) {
        recordEvent(projectId, recordId, eventType, syncStatus, "FEISHU_TO_PLATFORM",
            userId, null, errorCode, errorMessage);
    }

    private void recordEvent(
        Long projectId,
        String recordId,
        String eventType,
        String syncStatus,
        String syncDirection,
        Long userId,
        String changedFieldsJson,
        String errorCode,
        String errorMessage
    ) {
        jdbcTemplate.update("""
            INSERT INTO core_project_feishu_sync_events (
                project_id, event_type, sync_direction, sync_status, source_name,
                feishu_record_id, matched_by, changed_fields_json, error_code, error_message, created_by
            ) VALUES (
                :projectId, :eventType, :syncDirection, :syncStatus, :sourceName,
                :recordId, 'MANUAL_BINDING', :changedFieldsJson, :errorCode, :errorMessage, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("eventType", eventType)
            .addValue("syncDirection", syncDirection)
            .addValue("syncStatus", syncStatus)
            .addValue("sourceName", SOURCE_NAME)
            .addValue("recordId", recordId)
            .addValue("changedFieldsJson", changedFieldsJson)
            .addValue("errorCode", errorCode)
            .addValue("errorMessage", errorMessage)
            .addValue("operatorId", userId));
    }

    private String toCsv(List<FeishuBitableRecord> records) {
        if (records == null || records.isEmpty()) {
            throw new BusinessException("FEISHU_BITABLE_NO_RECORDS",
                "飞书多维表格没有读取到项目记录", HttpStatus.BAD_REQUEST);
        }
        Set<String> headers = new LinkedHashSet<>();
        headers.add("飞书记录ID");
        for (FeishuBitableRecord record : records) {
            headers.addAll(record.fields().keySet());
        }
        List<String> headerList = new ArrayList<>(headers);
        StringBuilder csv = new StringBuilder();
        csv.append(csvRow(headerList));
        for (FeishuBitableRecord record : records) {
            List<String> row = new ArrayList<>();
            for (String header : headerList) {
                row.add("飞书记录ID".equals(header) ? record.recordId() : record.fields().getOrDefault(header, ""));
            }
            csv.append('\n').append(csvRow(row));
        }
        return csv.toString();
    }

    private String csvRow(List<String> values) {
        return values.stream().map(this::csvEscape).reduce((left, right) -> left + "," + right).orElse("");
    }

    private String csvEscape(String value) {
        String text = value == null ? "" : value;
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private int maxRecords(ProjectBusinessProfileFeishuSyncRequest request) {
        int requested = request == null || request.maxRecords() == null ? properties.getMaxRecords() : request.maxRecords();
        return Math.max(1, Math.min(requested, Math.max(1, properties.getMaxRecords())));
    }

    private void requireSuperAdmin(Long userId) {
        if (isSuperAdmin(userId)) {
            return;
        }
        throw new BusinessException("FEISHU_BITABLE_SYNC_FORBIDDEN",
            "只有超级管理员可以读取飞书项目统计表", HttpStatus.FORBIDDEN);
    }

    private boolean isSuperAdmin(Long userId) {
        return systemRoles.isSuperAdmin(userId);
    }

    private String unavailableReason(boolean appCredentialConfigured, boolean bitableAppConfigured, boolean tableIdConfigured) {
        if (!properties.isEnabled()) {
            return "FEISHU_SYNC_DISABLED";
        }
        if (!appCredentialConfigured) {
            return "FEISHU_APP_CREDENTIAL_MISSING";
        }
        if (!bitableAppConfigured) {
            return "FEISHU_BITABLE_APP_MISSING";
        }
        if (!tableIdConfigured) {
            return "FEISHU_TABLE_ID_MISSING";
        }
        return "FEISHU_SYNC_NOT_CONFIGURED";
    }

    private static String safeBaseUrl(String baseUrl) {
        if (!hasText(baseUrl)) {
            return "https://open.feishu.cn/open-apis";
        }
        return baseUrl;
    }

    private record BindingProject(
        Long projectId,
        String projectCode,
        String projectName
    ) {
    }

    private record BindingRow(
        String recordId,
        BindingProject project
    ) {
    }

    private record PlatformProfile(
        Long projectId,
        String projectCode,
        String projectName,
        String contractClientName,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal projectProgressPercent,
        BigDecimal sourcePaymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        LocalDate plannedDeliveryDate,
        String currencyCode,
        String businessRemark,
        String stagePaymentSummaryJson,
        String feishuRecordId
    ) {
        BigDecimal paymentProgressPercent() {
            if (receivedAmount == null || contractAmount == null || contractAmount.compareTo(BigDecimal.ZERO) <= 0) {
                return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            }
            return receivedAmount
                .multiply(BigDecimal.valueOf(100))
                .divide(contractAmount, 2, RoundingMode.HALF_UP);
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
