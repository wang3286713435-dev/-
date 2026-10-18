package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceCandidateResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupDetailResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupItemResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupListResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupMemberResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceGroupResolveRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceRecoveryRequest;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceDtos.GovernanceRecoveryResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;
import org.springframework.http.HttpStatus;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StorageFileSourceGovernanceApplicationService {

    private static final String MODULE_CODE = "data-steward";
    private static final String NOTIFICATION_ROOT = "FILE_SOURCE_GOVERNANCE";
    private static final int MANUAL_GROUP_TARGET = 100;
    private static final Set<String> PROJECT_ADMIN_ROLES = Set.of("PROJECT_ADMIN");
    private static final Set<String> ACTIONS = Set.of(
        "CONFIRM_RELOCATION",
        "MARK_INDEPENDENT_COPY",
        "REQUEST_RESCAN",
        "CONFIRM_SOFT_RETIREMENT",
        "DEFER");
    private static final Set<String> ACTIVE_STATUSES = Set.of(
        "PENDING", "DEFERRED", "WAITING_RESCAN");

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final StorageHighConfidenceSourceGovernanceApplicationService
        highConfidenceGovernanceService;
    private final NotificationApplicationService notificationApplicationService;
    private final AuditLogApplicationService auditLogApplicationService;
    private final ObjectMapper objectMapper;

    public StorageFileSourceGovernanceApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        StorageHighConfidenceSourceGovernanceApplicationService
            highConfidenceGovernanceService,
        NotificationApplicationService notificationApplicationService,
        AuditLogApplicationService auditLogApplicationService,
        ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.highConfidenceGovernanceService = highConfidenceGovernanceService;
        this.notificationApplicationService = notificationApplicationService;
        this.auditLogApplicationService = auditLogApplicationService;
        this.objectMapper = objectMapper;
    }

    public GovernanceGroupListResponse list(
        Long userId,
        Long projectId,
        String status,
        String disposition,
        Integer pageNo,
        Integer pageSize
    ) {
        AccessScope scope = accessScope(userId);
        int safePage = pageNo == null ? 1 : Math.max(1, pageNo);
        int safeSize = pageSize == null ? 20 : Math.max(1, Math.min(100, pageSize));
        String normalizedStatus = normalizeFilter(status);
        String normalizedDisposition = normalizeFilter(disposition);
        if (projectId != null && !scope.superAdmin()) {
            requireProjectAdmin(userId, projectId);
        }
        QueryParts query = queryParts(
            scope, userId, projectId, normalizedStatus, normalizedDisposition);
        Long totalGroups = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM (
                SELECT governance.project_id, governance.aggregation_key
                """ + query.fromAndWhere() + """
                GROUP BY governance.project_id, governance.aggregation_key
            ) grouped
            """, query.parameters(), Long.class);
        Long affectedFileCount = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            """ + query.fromAndWhere(), query.parameters(), Long.class);
        QueryParts activeTargetQuery = queryParts(
            scope, userId, projectId, null, normalizedDisposition);
        Long largestProjectGroupCount = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(project_groups.group_count), 0)
            FROM (
                SELECT grouped.project_id, COUNT(1) AS group_count
                FROM (
                    SELECT governance.project_id, governance.aggregation_key
                    """ + activeTargetQuery.fromAndWhere() + """
                      AND governance.governance_status IN (
                          'PENDING', 'DEFERRED', 'WAITING_RESCAN'
                      )
                    GROUP BY governance.project_id, governance.aggregation_key
                ) grouped
                GROUP BY grouped.project_id
            ) project_groups
            """, activeTargetQuery.parameters(), Long.class);

        MapSqlParameterSource pageParameters = copyParameters(query.parameters())
            .addValue("limit", safeSize)
            .addValue("offset", (safePage - 1L) * safeSize);
        List<GroupRow> rows = jdbcTemplate.query("""
            SELECT governance.aggregation_key, governance.project_id,
                   project.code AS project_code, project.name AS project_name,
                   MIN(governance.evidence_kind) AS evidence_kind,
                   MIN(governance.disposition) AS disposition,
                   MIN(governance.confidence) AS confidence,
                   MIN(governance.governance_status) AS governance_status,
                   COALESCE(
                       MAX(scan_candidate.file_name),
                       MAX(file.original_name),
                       '待确认文件'
                   ) AS representative_file_name,
                   COUNT(1) AS affected_file_count,
                   COALESCE(MAX(JSON_LENGTH(
                       governance.candidate_binding_ids_json
                   )), 0) AS candidate_count,
                   MIN(CASE
                       WHEN governance.observed_checksum REGEXP '^[0-9a-f]{64}$'
                            AND governance.stable_observation_count >= 2
                       THEN 1 ELSE 0
                   END) AS full_evidence_ready,
                   MAX(governance.last_evidence_at) AS last_evidence_at,
                   BIT_XOR(CRC32(CONCAT(
                       governance.id, ':', governance.row_version, ':',
                       governance.evidence_hash
                   ))) AS group_row_version
            """ + query.fromAndWhere() + """
            GROUP BY governance.project_id, project.code, project.name,
                     governance.aggregation_key
            ORDER BY MAX(governance.last_evidence_at) DESC,
                     governance.aggregation_key
            LIMIT :limit OFFSET :offset
            """, pageParameters, this::mapGroupRow);
        List<GovernanceGroupItemResponse> items = rows.stream()
            .map(this::toResponse)
            .toList();
        long safeTotal = totalGroups == null ? 0L : totalGroups;
        long safeAffected = affectedFileCount == null ? 0L : affectedFileCount;
        return new GovernanceGroupListResponse(
            safeTotal,
            safeAffected,
            MANUAL_GROUP_TARGET,
            largestProjectGroupCount != null
                && largestProjectGroupCount > MANUAL_GROUP_TARGET,
            items);
    }

    public GovernanceGroupDetailResponse get(Long userId, String groupId) {
        String normalizedGroupId = normalizeOpaqueGroupId(groupId);
        AccessScope scope = accessScope(userId);
        GroupRow group = requireGroup(scope, userId, normalizedGroupId);
        List<MemberRow> members = memberRows(scope, userId, normalizedGroupId, false);
        return detailResponse(group, members);
    }

    @Transactional
    public GovernanceGroupDetailResponse resolve(
        Long userId,
        String groupId,
        GovernanceGroupResolveRequest request
    ) {
        String normalizedGroupId = normalizeOpaqueGroupId(groupId);
        NormalizedResolve normalized = normalizeResolve(request);
        AccessScope scope = accessScope(userId);
        GroupRow group = requireGroup(scope, userId, normalizedGroupId);
        requireProjectAdmin(userId, group.projectId());
        List<MemberRow> members = memberRows(scope, userId, normalizedGroupId, true).stream()
            .filter(member -> ACTIVE_STATUSES.contains(member.status()))
            .toList();
        if (members.isEmpty()) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_GROUP_ALREADY_RESOLVED",
                "治理组已处理，请刷新后查看。",
                HttpStatus.CONFLICT);
        }
        long currentVersion = groupVersion(members);
        if (currentVersion != normalized.rowVersion()) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_GROUP_VERSION_CONFLICT",
                "治理组证据已更新，请刷新后重试。",
                HttpStatus.CONFLICT);
        }
        validateActionForMembers(
            normalized.action(), normalized.candidateId(), members);
        if ("CONFIRM_RELOCATION".equals(normalized.action())) {
            for (MemberRow member : members) {
                highConfidenceGovernanceService.applyRelocation(
                    member.itemId(),
                    member.rowVersion(),
                    normalized.candidateId(),
                    userId,
                    normalized.note(),
                    false);
            }
        } else if ("MARK_INDEPENDENT_COPY".equals(normalized.action())) {
            for (MemberRow member : members) {
                highConfidenceGovernanceService.applyIndependentCopy(
                    member.itemId(),
                    member.rowVersion(),
                    normalized.candidateId(),
                    userId,
                    normalized.note());
            }
        } else if ("CONFIRM_SOFT_RETIREMENT".equals(normalized.action())) {
            for (MemberRow member : members) {
                highConfidenceGovernanceService.applySoftRetirement(
                    member.itemId(),
                    member.rowVersion(),
                    normalized.candidateId(),
                    userId,
                    normalized.note());
            }
        } else {
            applyNonMutatingResolution(userId, normalized, members);
        }
        auditLogApplicationService.record(
            group.projectId(),
            MODULE_CODE,
            "storage.file-source-governance.group.resolve",
            "FILE_SOURCE_GOVERNANCE_GROUP",
            normalizedGroupId,
            userId,
            Map.of(
                "action", normalized.action(),
                "memberCount", members.size(),
                "rowVersion", normalized.rowVersion(),
                "ruleVersion", StorageHighConfidenceSourceGovernanceApplicationService.RULE_VERSION));
        refreshProjectNotification(group.projectId());
        return get(userId, normalizedGroupId);
    }

    @Transactional
    public GovernanceRecoveryResponse restoreStaleLedgerRetirement(
        Long userId,
        Long executionId,
        GovernanceRecoveryRequest request
    ) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_CONFIRMATION_REQUIRED",
                "恢复台账必须 confirmed=true。",
                HttpStatus.BAD_REQUEST);
        }
        if (executionId == null || executionId <= 0 || request.rowVersion() == null
            || request.rowVersion() < 0) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_RECOVERY_REQUEST_INVALID",
                "恢复记录或行版本无效。",
                HttpStatus.BAD_REQUEST);
        }
        Long projectId;
        try {
            projectId = jdbcTemplate.queryForObject("""
                SELECT project_id
                FROM data_file_source_governance_executions
                WHERE id = :executionId
                  AND action = 'AUTO_RETIRE_STALE_LEDGER'
                  AND status = 'SUCCEEDED'
                  AND rolled_back_at IS NULL
                """, new MapSqlParameterSource("executionId", executionId), Long.class);
        } catch (EmptyResultDataAccessException exception) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_RECOVERY_NOT_FOUND",
                "恢复记录不存在、已恢复或状态已变化。",
                HttpStatus.NOT_FOUND);
        }
        if (projectId == null) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_RECOVERY_NOT_FOUND",
                "恢复记录不存在、已恢复或状态已变化。",
                HttpStatus.NOT_FOUND);
        }
        AccessScope scope = accessScope(userId);
        if (!scope.superAdmin()) {
            requireProjectAdmin(userId, projectId);
        }
        var restored = highConfidenceGovernanceService.restoreStaleLedgerRetirement(
            executionId,
            request.rowVersion(),
            userId,
            normalizeNote(request.note()));
        if (!Objects.equals(projectId, restored.projectId())) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_RECOVERY_SCOPE_CONFLICT",
                "恢复记录项目归属已变化。",
                HttpStatus.CONFLICT);
        }
        return new GovernanceRecoveryResponse(
            restored.executionId(),
            restored.projectId(),
            "RESTORE_STALE_LEDGER",
            "ROLLED_BACK");
    }

    @Transactional
    public int refreshProjectNotification(Long projectId) {
        if (projectId == null) {
            return 0;
        }
        GroupNotificationCounts counts = notificationCounts(projectId);
        String projectPrefix = notificationPrefix(projectId);
        notificationApplicationService.resolveNotificationsByCodePrefix(projectPrefix);
        if (counts.totalGroups() == 0) {
            return 0;
        }
        String prefix = projectPrefix + ":EVIDENCE:"
            + notificationEvidenceVersion(projectId);
        String severity = counts.totalGroups() > MANUAL_GROUP_TARGET
            ? "CRITICAL" : "WARNING";
        String title = counts.totalGroups() > MANUAL_GROUP_TARGET
            ? "文件来源治理组超过人工目标"
            : "有文件来源问题需要确认";
        String message = "当前有 " + counts.totalGroups() + " 个治理组，影响 "
            + counts.affectedFileCount() + " 个文件，请按证据确认处理。";
        String actionUrl = "/data-steward/quality?projectId=" + projectId;
        int notified = notificationApplicationService.notifyProjectRoleUsers(
            projectId,
            PROJECT_ADMIN_ROLES,
            prefix,
            "FILE_SOURCE_GOVERNANCE_REQUIRED",
            severity,
            title,
            message,
            MODULE_CODE,
            "PROJECT",
            String.valueOf(projectId),
            "去确认",
            actionUrl);
        if (notified == 0 || counts.totalGroups() > MANUAL_GROUP_TARGET) {
            notificationApplicationService.notifySuperAdmins(
                prefix + ":SUPERADMIN",
                "FILE_SOURCE_GOVERNANCE_REQUIRED",
                severity,
                title,
                notified == 0 ? message + " 当前项目没有项目管理员，已回退通知超级管理员。" : message,
                MODULE_CODE,
                "PROJECT",
                String.valueOf(projectId),
                "去确认",
                actionUrl);
        }
        return notified;
    }

    @Transactional
    public void refreshProjects(List<Long> projectIds) {
        if (projectIds == null) {
            return;
        }
        projectIds.stream().filter(Objects::nonNull).distinct()
            .forEach(this::refreshProjectNotification);
    }

    @Transactional
    public void refreshPendingProjectNotifications(int limit) {
        List<Long> projectIds = jdbcTemplate.query("""
            SELECT project_id
            FROM data_file_source_governance_items
            WHERE deleted = 0
              AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
            GROUP BY project_id
            ORDER BY MAX(last_evidence_at) DESC, project_id
            LIMIT :limit
            """, new MapSqlParameterSource(
            "limit", Math.max(1, Math.min(limit, 25))),
            (rs, rowNum) -> rs.getLong("project_id"));
        refreshProjects(projectIds);
    }

    private QueryParts queryParts(
        AccessScope scope,
        Long userId,
        Long projectId,
        String status,
        String disposition
    ) {
        StringBuilder where = new StringBuilder("""
            FROM data_file_source_governance_items governance
            JOIN core_projects project
              ON project.id = governance.project_id
             AND project.deleted = 0
            LEFT JOIN data_file_source_bindings display_binding
              ON display_binding.id = COALESCE(
                  governance.binding_id,
                  CAST(JSON_UNQUOTE(JSON_EXTRACT(
                      governance.candidate_binding_ids_json, '$[0]'
                  )) AS UNSIGNED)
              )
             AND display_binding.project_id = governance.project_id
             AND display_binding.deleted = 0
            LEFT JOIN data_file_resources file
              ON file.id = display_binding.file_id
             AND file.project_id = governance.project_id
            LEFT JOIN data_asset_scan_candidates scan_candidate
              ON scan_candidate.id = governance.latest_scan_candidate_id
             AND scan_candidate.deleted = 0
            WHERE governance.deleted = 0
            """);
        MapSqlParameterSource parameters = new MapSqlParameterSource();
        if (!scope.superAdmin()) {
            where.append("""
                  AND EXISTS (
                      SELECT 1
                      FROM core_user_project_roles assignment
                      JOIN core_roles role
                        ON role.id = assignment.role_id
                       AND role.deleted = 0
                       AND role.code = 'PROJECT_ADMIN'
                      WHERE assignment.user_id = :userId
                        AND assignment.project_id = governance.project_id
                        AND assignment.deleted = 0
                  )
                """);
            parameters.addValue("userId", userId);
        }
        if (projectId != null) {
            where.append(" AND governance.project_id = :projectId\n");
            parameters.addValue("projectId", projectId);
        }
        if (status != null) {
            where.append(" AND governance.governance_status = :status\n");
            parameters.addValue("status", status);
        }
        if (disposition != null) {
            where.append(" AND governance.disposition = :disposition\n");
            parameters.addValue("disposition", disposition);
        }
        return new QueryParts(where.toString(), parameters);
    }

    private GroupRow requireGroup(AccessScope scope, Long userId, String groupId) {
        QueryParts query = queryParts(scope, userId, null, null, null);
        MapSqlParameterSource parameters = copyParameters(query.parameters())
            .addValue("groupId", groupId);
        List<GroupRow> rows = jdbcTemplate.query("""
            SELECT governance.aggregation_key, governance.project_id,
                   project.code AS project_code, project.name AS project_name,
                   MIN(governance.evidence_kind) AS evidence_kind,
                   MIN(governance.disposition) AS disposition,
                   MIN(governance.confidence) AS confidence,
                   MIN(governance.governance_status) AS governance_status,
                   COALESCE(
                       MAX(scan_candidate.file_name),
                       MAX(file.original_name),
                       '待确认文件'
                   ) AS representative_file_name,
                   COUNT(1) AS affected_file_count,
                   COALESCE(MAX(JSON_LENGTH(
                       governance.candidate_binding_ids_json
                   )), 0) AS candidate_count,
                   MIN(CASE
                       WHEN governance.observed_checksum REGEXP '^[0-9a-f]{64}$'
                            AND governance.stable_observation_count >= 2
                       THEN 1 ELSE 0
                   END) AS full_evidence_ready,
                   MAX(governance.last_evidence_at) AS last_evidence_at,
                   BIT_XOR(CRC32(CONCAT(
                       governance.id, ':', governance.row_version, ':',
                       governance.evidence_hash
                   ))) AS group_row_version
            """ + query.fromAndWhere() + """
              AND governance.aggregation_key = :groupId
            GROUP BY governance.project_id, project.code, project.name,
                     governance.aggregation_key
            LIMIT 1
            """, parameters, this::mapGroupRow);
        if (rows.isEmpty()) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_GROUP_NOT_FOUND",
                "治理组不存在或无权访问。",
                HttpStatus.NOT_FOUND);
        }
        return rows.getFirst();
    }

    private List<MemberRow> memberRows(
        AccessScope scope,
        Long userId,
        String groupId,
        boolean forUpdate
    ) {
        QueryParts query = queryParts(scope, userId, null, null, null);
        MapSqlParameterSource parameters = copyParameters(query.parameters())
            .addValue("groupId", groupId);
        return jdbcTemplate.query("""
            SELECT governance.id, governance.project_id,
                   governance.evidence_kind, governance.disposition,
                   governance.confidence, governance.governance_status,
                   governance.candidate_binding_ids_json,
                   governance.observed_checksum,
                   governance.stable_observation_count,
                   governance.evidence_hash, governance.last_evidence_at,
                   governance.row_version,
                   COALESCE(
                       scan_candidate.file_name,
                       file.original_name,
                       '待确认文件'
                   ) AS file_name
            """ + query.fromAndWhere() + """
              AND governance.aggregation_key = :groupId
            ORDER BY governance.id
            """ + (forUpdate ? " FOR UPDATE" : ""),
            parameters, (rs, rowNum) -> new MemberRow(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getString("evidence_kind"),
                rs.getString("disposition"),
                rs.getString("confidence"),
                rs.getString("governance_status"),
                rs.getString("candidate_binding_ids_json"),
                rs.getString("observed_checksum"),
                rs.getInt("stable_observation_count"),
                rs.getString("evidence_hash"),
                rs.getTimestamp("last_evidence_at") == null
                    ? null : rs.getTimestamp("last_evidence_at").toInstant(),
                rs.getLong("row_version"),
                rs.getString("file_name")));
    }

    private GovernanceGroupMemberResponse toMemberResponse(MemberRow row) {
        return new GovernanceGroupMemberResponse(
            opaqueMemberId(row),
            row.fileName(),
            row.issueType(),
            row.disposition(),
            row.confidence(),
            row.status(),
            row.lastEvidenceAt(),
            row.rowVersion(),
            candidates(row.projectId(), row.candidateBindingIdsJson()));
    }

    private List<GovernanceCandidateResponse> candidates(
        Long projectId,
        String candidateBindingIdsJson
    ) {
        List<Long> bindingIds =
            highConfidenceGovernanceService.parseCandidateBindingIds(candidateBindingIdsJson);
        if (bindingIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT binding.id, file.original_name, binding.size_bytes,
                   file.process_status
            FROM data_file_source_bindings binding
            JOIN data_file_resources file
              ON file.id = binding.file_id
             AND file.project_id = binding.project_id
             AND file.deleted = 0
            WHERE binding.project_id = :projectId
              AND binding.id IN (:bindingIds)
              AND binding.deleted = 0
            ORDER BY binding.id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("bindingIds", bindingIds), (rs, rowNum) ->
            new GovernanceCandidateResponse(
                highConfidenceGovernanceService.opaqueCandidateId(
                    projectId, rs.getLong("id")),
                rs.getString("original_name"),
                rs.getObject("size_bytes", Long.class),
                rs.getString("process_status")));
    }

    private void applyNonMutatingResolution(
        Long userId,
        NormalizedResolve request,
        List<MemberRow> members
    ) {
        String status = switch (request.action()) {
            case "REQUEST_RESCAN" -> "WAITING_RESCAN";
            case "DEFER" -> "DEFERRED";
            default -> throw new IllegalStateException("Unsupported governance action");
        };
        String disposition = switch (request.action()) {
            case "REQUEST_RESCAN" -> "WAIT_SOURCE_STABILITY";
            case "DEFER" -> "GOVERNANCE_REQUIRED";
            default -> throw new IllegalStateException("Unsupported governance action");
        };
        for (MemberRow member : members) {
            String before = json(Map.of(
                "status", member.status(),
                "disposition", member.disposition(),
                "evidenceHash", member.evidenceHash()));
            String after = json(Map.of(
                "status", status,
                "disposition", disposition,
                "action", request.action()));
            insertGenericExecution(userId, request.action(), member, before, after);
            int updated = jdbcTemplate.update("""
                UPDATE data_file_source_governance_items
                SET governance_status = :status,
                    disposition = :disposition,
                    review_note = :note,
                    reviewed_by = :userId,
                    reviewed_at = CURRENT_TIMESTAMP,
                    applied_action = :action,
                    applied_by = :userId,
                    applied_at = CURRENT_TIMESTAMP,
                    execution_snapshot_json = CAST(:afterSnapshot AS JSON),
                    rollback_snapshot_json = CAST(:beforeSnapshot AS JSON),
                    updated_by = :userId,
                    row_version = row_version + 1
                WHERE id = :itemId
                  AND row_version = :rowVersion
                  AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
                  AND deleted = 0
                """, new MapSqlParameterSource()
                .addValue("status", status)
                .addValue("disposition", disposition)
                .addValue("note", request.note())
                .addValue("userId", userId)
                .addValue("action", request.action())
                .addValue("afterSnapshot", after)
                .addValue("beforeSnapshot", before)
                .addValue("itemId", member.itemId())
                .addValue("rowVersion", member.rowVersion()));
            if (updated != 1) {
                throw new BusinessException(
                    "FILE_SOURCE_GOVERNANCE_ITEM_VERSION_CONFLICT",
                    "治理项已更新，请刷新后重试。",
                    HttpStatus.CONFLICT);
            }
        }
    }

    private void insertGenericExecution(
        Long userId,
        String action,
        MemberRow member,
        String before,
        String after
    ) {
        int inserted = jdbcTemplate.update("""
            INSERT INTO data_file_source_governance_executions (
                governance_item_id, project_id, request_id, action, status,
                rule_version, evidence_hash, aggregation_key,
                expected_item_row_version, before_snapshot_json,
                after_snapshot_json, rollback_snapshot_json,
                executed_by, executed_at
            )
            SELECT id, project_id, :requestId, :action, 'SUCCEEDED',
                   rule_version, evidence_hash, aggregation_key,
                   row_version, CAST(:beforeSnapshot AS JSON),
                   CAST(:afterSnapshot AS JSON), CAST(:beforeSnapshot AS JSON),
                   :userId, CURRENT_TIMESTAMP
            FROM data_file_source_governance_items
            WHERE id = :itemId
              AND row_version = :rowVersion
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("requestId", UUID.randomUUID().toString())
            .addValue("action", action)
            .addValue("beforeSnapshot", before)
            .addValue("afterSnapshot", after)
            .addValue("userId", userId)
            .addValue("itemId", member.itemId())
            .addValue("rowVersion", member.rowVersion()));
        if (inserted != 1) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_ITEM_VERSION_CONFLICT",
                "治理项已更新，请刷新后重试。",
                HttpStatus.CONFLICT);
        }
    }

    private void validateActionForMembers(
        String action,
        String candidateId,
        List<MemberRow> members
    ) {
        for (MemberRow member : members) {
            List<Long> bindingIds = highConfidenceGovernanceService
                .parseCandidateBindingIds(member.candidateBindingIdsJson());
            if (!allowedActions(
                member.issueType(), member.disposition(), member.status(),
                member.confidence(), bindingIds.size(), member.fullEvidenceReady())
                .contains(action)) {
                throw new BusinessException(
                    "FILE_SOURCE_GOVERNANCE_ACTION_NOT_ALLOWED",
                    "治理组当前不允许执行所选动作。",
                    HttpStatus.CONFLICT);
            }
            if (Set.of(
                "CONFIRM_RELOCATION",
                "MARK_INDEPENDENT_COPY",
                "CONFIRM_SOFT_RETIREMENT"
            ).contains(action)) {
                if (bindingIds.size() > 1 && candidateId == null) {
                    if (!"MARK_INDEPENDENT_COPY".equals(action)) {
                        throw new BusinessException(
                            "FILE_SOURCE_GOVERNANCE_CANDIDATE_REQUIRED",
                            "多个候选时必须明确选择 candidateId。",
                            HttpStatus.BAD_REQUEST);
                    }
                }
                if (candidateId != null && bindingIds.stream().noneMatch(bindingId ->
                    highConfidenceGovernanceService
                        .opaqueCandidateId(member.projectId(), bindingId)
                        .equals(candidateId))) {
                    throw new BusinessException(
                        "FILE_SOURCE_GOVERNANCE_CANDIDATE_INVALID",
                        "所选候选不属于当前证据组，或证据已更新。",
                        HttpStatus.CONFLICT);
                }
            }
        }
    }

    private GovernanceGroupItemResponse toResponse(GroupRow row) {
        return new GovernanceGroupItemResponse(
            row.groupId(),
            row.projectId(),
            row.projectCode(),
            row.projectName(),
            row.issueType(),
            row.disposition(),
            row.confidence(),
            row.representativeFileName(),
            row.affectedFileCount(),
            row.candidateCount(),
            reason(row.issueType(), row.disposition()),
            suggestedAction(row.issueType(), row.disposition()),
            row.status(),
            row.lastEvidenceAt(),
            row.rowVersion(),
            allowedActions(
                row.issueType(), row.disposition(), row.status(), row.confidence(),
                row.candidateCount(), row.fullEvidenceReady()));
    }

    List<String> allowedActions(
        String issueType,
        String disposition,
        String status,
        String confidence,
        int candidateCount,
        boolean fullEvidenceReady
    ) {
        if (!ACTIVE_STATUSES.contains(status)) {
            return List.of();
        }
        List<String> actions = new ArrayList<>();
        if ("SOFT_RETIREMENT_CANDIDATE".equals(issueType)
            && candidateCount == 1
            && fullEvidenceReady
            && "HIGH".equals(confidence)) {
            actions.add("CONFIRM_SOFT_RETIREMENT");
        } else if (relocationCandidateIssue(issueType)
            && candidateCount > 0
            && fullEvidenceReady
            && relocationEvidenceEligible(disposition)
            && "HIGH".equals(confidence)) {
            actions.add("CONFIRM_RELOCATION");
        }
        if (relocationCandidateIssue(issueType)
            && candidateCount > 0
            && fullEvidenceReady
            && relocationEvidenceEligible(disposition)
            && "HIGH".equals(confidence)) {
            actions.add("MARK_INDEPENDENT_COPY");
        }
        actions.add("REQUEST_RESCAN");
        actions.add("DEFER");
        return List.copyOf(actions);
    }

    private boolean relocationCandidateIssue(String issueType) {
        return Set.of(
            "UNIQUE_FILE_KEY_RELOCATION_CANDIDATE",
            "UNIQUE_CHECKSUM_RELOCATION_CANDIDATE",
            "CHECKSUM_RELOCATION_HASH_PENDING",
            "AMBIGUOUS_FILE_KEY",
            "AMBIGUOUS_CHECKSUM",
            "QUICK_FINGERPRINT_CANDIDATE"
        ).contains(issueType);
    }

    private boolean relocationEvidenceEligible(String disposition) {
        return Set.of("AUTO_APPLY_ELIGIBLE", "MANUAL_APPLY_ELIGIBLE")
            .contains(disposition);
    }

    private GovernanceGroupDetailResponse detailResponse(
        GroupRow group,
        List<MemberRow> members
    ) {
        GovernanceGroupItemResponse base = toResponse(group);
        Map<String, GovernanceCandidateResponse> candidateById = new LinkedHashMap<>();
        for (MemberRow member : members) {
            for (GovernanceCandidateResponse candidate :
                candidates(member.projectId(), member.candidateBindingIdsJson())) {
                candidateById.putIfAbsent(candidate.candidateId(), candidate);
            }
        }
        return new GovernanceGroupDetailResponse(
            base.groupId(),
            base.projectId(),
            base.projectCode(),
            base.projectName(),
            base.issueType(),
            base.disposition(),
            base.confidence(),
            base.representativeFileName(),
            base.affectedFileCount(),
            base.candidateCount(),
            base.reason(),
            base.suggestedAction(),
            base.status(),
            base.lastEvidenceAt(),
            base.rowVersion(),
            base.allowedActions(),
            List.copyOf(candidateById.values()),
            members.stream().map(this::toMemberResponse).toList());
    }

    String reason(String issueType, String disposition) {
        if ("WAIT_FULL_CHECKSUM".equals(disposition)) {
            return "候选仍在等待治理小批计算完整 SHA-256。";
        }
        return switch (issueType) {
            case "UNIQUE_FILE_KEY_RELOCATION_CANDIDATE",
                 "UNIQUE_CHECKSUM_RELOCATION_CANDIDATE",
                 "CHECKSUM_RELOCATION_HASH_PENDING" ->
                "完整巡检发现原来源缺失，并发现可能的同项目改名或移动文件。";
            case "AMBIGUOUS_FILE_KEY", "AMBIGUOUS_CHECKSUM" ->
                "同一来源证据命中多个业务候选，平台不能自动选择。";
            case "SOURCE_REPLACEMENT_AMBIGUITY" ->
                "旧来源已确认缺失，但同名同大小命中多个当前 NAS 文件，平台不能自动选择。";
            case "QUICK_FINGERPRINT_CANDIDATE" ->
                "当前只有快速指纹线索，不能据此自动合并。";
            case "SOFT_RETIREMENT_CANDIDATE" ->
                "历史重复台账来源已确认缺失且当前没有业务引用。";
            case "STALE_UNREFERENCED_LEDGER" ->
                "历史来源已确认缺失，记录无对象且无业务引用；最新完整 NAS 巡检仍未发现该来源。";
            case "OBJECTIFICATION_SOURCE_UNREADABLE" ->
                "对象化失败项的 NAS 来源当前缺失或不可读取。";
            case "OBJECTIFICATION_SOURCE_CHANGED" ->
                "对象化期间源文件持续变化，平台无法安全固化当前版本。";
            case "SOURCE_MISSING" ->
                "完整台账确认来源缺失，且当前没有可读取的对象副本。";
            default -> "来源证据不足或存在业务冲突，需要项目管理员确认。";
        };
    }

    String suggestedAction(String issueType, String disposition) {
        if ("WAIT_FULL_CHECKSUM".equals(disposition)) {
            return "等待治理小批完成完整校验，或请求重新巡检。";
        }
        if ("SOFT_RETIREMENT_CANDIDATE".equals(issueType)) {
            return "确认无引用后软退役历史台账；不会删除 NAS 或 MinIO 字节。";
        }
        if ("STALE_UNREFERENCED_LEDGER".equals(issueType)) {
            return "等待平台自动软退役旧空台账；不会删除 NAS 或 MinIO 字节。";
        }
        if (issueType != null && issueType.startsWith("OBJECTIFICATION_")) {
            return "修复来源或台账后请求重新巡检；证据恢复前问题会继续保留。";
        }
        if (issueType != null && issueType.startsWith("AMBIGUOUS")) {
            return "核对业务身份后选择对应候选，或标记为独立副本。";
        }
        if ("SOURCE_REPLACEMENT_AMBIGUITY".equals(issueType)) {
            return "核对候选文件后请求重新巡检；证据唯一前平台不会自动合并资产。";
        }
        return "确认改名或移动、标记独立副本，或要求重新巡检。";
    }

    private GroupNotificationCounts notificationCounts(Long projectId) {
        List<GroupNotificationCounts> rows = jdbcTemplate.query("""
            SELECT COUNT(1) AS total_groups,
                   COALESCE(SUM(grouped.affected_file_count), 0) AS affected_file_count
            FROM (
                SELECT aggregation_key, COUNT(1) AS affected_file_count
                FROM data_file_source_governance_items
                WHERE project_id = :projectId
                  AND deleted = 0
                  AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
                GROUP BY aggregation_key
            ) grouped
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) ->
            new GroupNotificationCounts(
                rs.getLong("total_groups"),
                rs.getLong("affected_file_count")));
        return rows.isEmpty() ? new GroupNotificationCounts(0, 0) : rows.getFirst();
    }

    private String notificationEvidenceVersion(Long projectId) {
        List<String> evidenceRows = jdbcTemplate.query("""
            SELECT aggregation_key, evidence_kind, disposition,
                   BIT_XOR(CRC32(CONCAT(id, ':', row_version, ':', evidence_hash)))
                       AS evidence_version
            FROM data_file_source_governance_items
            WHERE project_id = :projectId
              AND deleted = 0
              AND governance_status IN ('PENDING', 'DEFERRED', 'WAITING_RESCAN')
            GROUP BY aggregation_key, evidence_kind, disposition
            ORDER BY aggregation_key, evidence_kind, disposition
            """, new MapSqlParameterSource("projectId", projectId), (rs, rowNum) ->
            String.join(":",
                rs.getString("aggregation_key"),
                rs.getString("evidence_kind"),
                rs.getString("disposition"),
                String.valueOf(rs.getLong("evidence_version"))));
        return sha256(String.join("|", evidenceRows)).substring(0, 24);
    }

    private AccessScope accessScope(Long userId) {
        if (userId == null) {
            throw forbidden();
        }
        List<Boolean> rows = jdbcTemplate.query("""
            SELECT EXISTS (
                SELECT 1
                FROM core_user_system_roles assignment
                JOIN core_system_roles role
                  ON role.id = assignment.system_role_id
                 AND role.code = 'SUPER_ADMIN'
                 AND role.deleted = 0
                WHERE assignment.user_id = employee.id
                  AND assignment.deleted = 0
            ) AS super_admin
            FROM core_users employee
            WHERE employee.id = :userId
              AND employee.deleted = 0
              AND employee.status = 'ACTIVE'
            """, new MapSqlParameterSource("userId", userId),
            (rs, rowNum) -> rs.getBoolean("super_admin"));
        if (rows.isEmpty()) {
            throw forbidden();
        }
        return new AccessScope(Boolean.TRUE.equals(rows.getFirst()));
    }

    private void requireProjectAdmin(Long userId, Long projectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM core_users user
            JOIN core_projects project
              ON project.id = :projectId
             AND project.deleted = 0
            LEFT JOIN core_user_project_roles assignment
              ON assignment.user_id = user.id
             AND assignment.project_id = project.id
             AND assignment.deleted = 0
            LEFT JOIN core_roles role
              ON role.id = assignment.role_id
             AND role.deleted = 0
            WHERE user.id = :userId
              AND user.deleted = 0
              AND user.status = 'ACTIVE'
              AND (
                  role.code = 'PROJECT_ADMIN'
                  OR EXISTS (
                      SELECT 1
                      FROM core_user_system_roles system_assignment
                      JOIN core_system_roles system_role
                        ON system_role.id = system_assignment.system_role_id
                       AND system_role.code = 'SUPER_ADMIN'
                       AND system_role.deleted = 0
                      WHERE system_assignment.user_id = user.id
                        AND system_assignment.deleted = 0
                  )
              )
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectId", projectId), Integer.class);
        if (count == null || count == 0) {
            throw forbidden();
        }
    }

    private BusinessException forbidden() {
        return new BusinessException(
            "FILE_SOURCE_GOVERNANCE_PROJECT_ADMIN_REQUIRED",
            "只有当前项目管理员可以查看或处理文件来源治理组。",
            HttpStatus.FORBIDDEN);
    }

    private NormalizedResolve normalizeResolve(GovernanceGroupResolveRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_CONFIRMATION_REQUIRED",
                "整改操作必须 confirmed=true。",
                HttpStatus.BAD_REQUEST);
        }
        String action = normalizeFilter(request.action());
        if (action == null || !ACTIONS.contains(action) || request.rowVersion() == null
            || request.rowVersion() < 0) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_RESOLVE_REQUEST_INVALID",
                "整改动作或行版本无效。",
                HttpStatus.BAD_REQUEST);
        }
        String candidateId = normalizeOpaqueCandidate(request.candidateId());
        String note = normalizeNote(request.note());
        return new NormalizedResolve(
            action, candidateId, request.rowVersion(), note);
    }

    private String normalizeOpaqueCandidate(String candidateId) {
        if (candidateId == null || candidateId.isBlank()) {
            return null;
        }
        String normalized = candidateId.trim().toLowerCase(Locale.ROOT);
        if (normalized.matches("\\d+") || !normalized.matches("^[0-9a-f]{64}$")) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_CANDIDATE_INVALID",
                "candidateId 必须是 opaque string，不能使用内部主键。",
                HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeOpaqueGroupId(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_GROUP_ID_INVALID",
                "groupId 不能为空。",
                HttpStatus.BAD_REQUEST);
        }
        String normalized = groupId.trim().toLowerCase(Locale.ROOT);
        if (normalized.matches("\\d+") || !normalized.matches("^[0-9a-f]{64}$")) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_GROUP_ID_INVALID",
                "groupId 必须是 opaque string，不能使用内部主键。",
                HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("^[A-Z0-9_]{1,64}$")) {
            throw new BusinessException(
                "FILE_SOURCE_GOVERNANCE_FILTER_INVALID",
                "治理筛选条件无效。",
                HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String normalizeNote(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        String normalized = note.trim();
        return normalized.length() <= 512 ? normalized : normalized.substring(0, 512);
    }

    private long groupVersion(List<MemberRow> members) {
        long version = 0L;
        for (MemberRow member : members) {
            CRC32 crc = new CRC32();
            crc.update((member.itemId() + ":" + member.rowVersion() + ":"
                + member.evidenceHash()).getBytes(StandardCharsets.UTF_8));
            version ^= crc.getValue();
        }
        return version;
    }

    private String opaqueMemberId(MemberRow row) {
        return sha256("M3Y5A2-D1:MEMBER:" + row.projectId() + ":" + row.itemId());
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize governance snapshot", exception);
        }
    }

    private String notificationPrefix(Long projectId) {
        return NOTIFICATION_ROOT + ":PROJECT:" + projectId;
    }

    private GroupRow mapGroupRow(java.sql.ResultSet rs, int rowNum)
        throws java.sql.SQLException {
        Timestamp evidenceAt = rs.getTimestamp("last_evidence_at");
        return new GroupRow(
            rs.getString("aggregation_key"),
            rs.getLong("project_id"),
            rs.getString("project_code"),
            rs.getString("project_name"),
            rs.getString("evidence_kind"),
            rs.getString("disposition"),
            rs.getString("confidence"),
            rs.getString("representative_file_name"),
            rs.getLong("affected_file_count"),
            rs.getInt("candidate_count"),
            rs.getInt("full_evidence_ready") == 1,
            rs.getString("governance_status"),
            evidenceAt == null ? null : evidenceAt.toInstant(),
            rs.getLong("group_row_version"));
    }

    private MapSqlParameterSource copyParameters(MapSqlParameterSource source) {
        MapSqlParameterSource copy = new MapSqlParameterSource();
        for (String name : source.getParameterNames()) {
            copy.addValue(name, source.getValue(name));
        }
        return copy;
    }

    private record QueryParts(
        String fromAndWhere,
        MapSqlParameterSource parameters
    ) {
    }

    private record AccessScope(boolean superAdmin) {
    }

    private record GroupRow(
        String groupId,
        Long projectId,
        String projectCode,
        String projectName,
        String issueType,
        String disposition,
        String confidence,
        String representativeFileName,
        long affectedFileCount,
        int candidateCount,
        boolean fullEvidenceReady,
        String status,
        Instant lastEvidenceAt,
        long rowVersion
    ) {
    }

    private record MemberRow(
        Long itemId,
        Long projectId,
        String issueType,
        String disposition,
        String confidence,
        String status,
        String candidateBindingIdsJson,
        String observedChecksum,
        int stableObservationCount,
        String evidenceHash,
        Instant lastEvidenceAt,
        long rowVersion,
        String fileName
    ) {
        boolean fullEvidenceReady() {
            return observedChecksum != null
                && observedChecksum.matches("^[0-9a-fA-F]{64}$")
                && stableObservationCount >= 2;
        }
    }

    private record NormalizedResolve(
        String action,
        String candidateId,
        long rowVersion,
        String note
    ) {
    }

    private record GroupNotificationCounts(
        long totalGroups,
        long affectedFileCount
    ) {
    }
}
