package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.NasScanCompletedEvent;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.RelocationAmbiguityItemResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.RelocationCandidateResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.RelocationSelectionRequest;
import com.zhuoyu.delivery.shared.api.PageResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StorageRelocationAmbiguityApplicationService {

    private static final String MODULE_CODE = "data-steward";
    private static final String NOTIFICATION_ROOT = "STORAGE_RELOCATION_AMBIGUITY";
    private static final Set<String> PROJECT_ADMIN_ROLE = Set.of("PROJECT_ADMIN");

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final StorageReconciliationGovernanceApplicationService governanceApplicationService;
    private final NotificationApplicationService notificationApplicationService;
    private final AuditLogApplicationService auditLogApplicationService;
    private final ObjectMapper objectMapper;

    public StorageRelocationAmbiguityApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        StorageReconciliationGovernanceApplicationService governanceApplicationService,
        NotificationApplicationService notificationApplicationService,
        AuditLogApplicationService auditLogApplicationService,
        ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.governanceApplicationService = governanceApplicationService;
        this.notificationApplicationService = notificationApplicationService;
        this.auditLogApplicationService = auditLogApplicationService;
        this.objectMapper = objectMapper;
    }

    public PageResponse<RelocationAmbiguityItemResponse> list(
        Long userId,
        Long projectId,
        Integer pageNo,
        Integer pageSize
    ) {
        requireProjectAdmin(userId, projectId);
        int safePage = pageNo == null ? 1 : Math.max(1, pageNo);
        int safeSize = pageSize == null ? 20 : Math.max(1, Math.min(100, pageSize));
        int offset = (safePage - 1) * safeSize;
        MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("limit", safeSize)
            .addValue("offset", offset);
        Long total = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_storage_reconciliation_items item
            JOIN data_storage_reconciliation_batches batch
              ON batch.id = item.batch_id AND batch.deleted = 0 AND batch.status <> 'CANCELED'
            WHERE item.project_id = :projectId
              AND item.deleted = 0
              AND item.match_status = 'AMBIGUOUS'
              AND batch.id = (
                  SELECT MAX(latest.id)
                  FROM data_storage_reconciliation_batches latest
                  WHERE latest.project_id = :projectId
                    AND latest.deleted = 0
                    AND latest.status <> 'CANCELED'
              )
            """, params, Long.class);
        List<AmbiguityRow> rows = jdbcTemplate.query("""
            SELECT item.batch_id, item.id AS item_id, item.project_id,
                   item.source_file_name, item.source_size_bytes, item.source_path_hint,
                   item.candidate_file_ids_json, item.row_version, item.updated_at
            FROM data_storage_reconciliation_items item
            JOIN data_storage_reconciliation_batches batch
              ON batch.id = item.batch_id AND batch.deleted = 0 AND batch.status <> 'CANCELED'
            WHERE item.project_id = :projectId
              AND item.deleted = 0
              AND item.match_status = 'AMBIGUOUS'
              AND batch.id = (
                  SELECT MAX(latest.id)
                  FROM data_storage_reconciliation_batches latest
                  WHERE latest.project_id = :projectId
                    AND latest.deleted = 0
                    AND latest.status <> 'CANCELED'
              )
            ORDER BY item.id
            LIMIT :limit OFFSET :offset
            """, params, (rs, rowNum) -> new AmbiguityRow(
            rs.getLong("batch_id"),
            rs.getLong("item_id"),
            rs.getLong("project_id"),
            rs.getString("source_file_name"),
            rs.getLong("source_size_bytes"),
            rs.getString("source_path_hint"),
            parseCandidateIds(rs.getString("candidate_file_ids_json")),
            rs.getLong("row_version"),
            instant(rs.getTimestamp("updated_at"))
        ));
        List<RelocationAmbiguityItemResponse> items = rows.stream()
            .map(row -> new RelocationAmbiguityItemResponse(
                row.batchId(), row.itemId(), row.projectId(), row.sourceFileName(), row.sourceSizeBytes(),
                row.sourcePathHint(), candidates(row.projectId(), row.candidateFileIds()),
                row.rowVersion(), row.updatedAt()))
            .toList();
        return new PageResponse<>(items, safePage, safeSize, total == null ? 0 : total);
    }

    @Transactional
    public RelocationAmbiguityItemResponse resolve(
        Long userId,
        Long projectId,
        Long batchId,
        Long itemId,
        RelocationSelectionRequest request
    ) {
        requireProjectAdmin(userId, projectId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("CONFIRMATION_REQUIRED", "请确认后再提交文件位置。", HttpStatus.BAD_REQUEST);
        }
        if (request.candidateFileId() == null || request.rowVersion() == null) {
            throw new BusinessException(
                "STORAGE_RELOCATION_SELECTION_INVALID",
                "请选择候选文件并刷新后重试。",
                HttpStatus.BAD_REQUEST
            );
        }
        AmbiguityItemRecord item = requireAmbiguityItem(projectId, batchId, itemId);
        if (request.rowVersion() != item.rowVersion()) {
            throw new BusinessException(
                "STORAGE_RELOCATION_ITEM_VERSION_CONFLICT",
                "确认任务已更新，请刷新后重试。",
                HttpStatus.CONFLICT
            );
        }
        StorageRelocationAmbiguityPolicy.FileEvidence source = requireFileEvidence(item.sourceFileId());
        StorageRelocationAmbiguityPolicy.FileEvidence candidate = requireFileEvidence(request.candidateFileId());
        StorageRelocationAmbiguityPolicy.validateSelection(
            projectId, source, candidate, item.candidateFileIds());

        int updated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_items
            SET candidate_file_id = :candidateFileId,
                candidate_file_ids_json = :candidateFileIdsJson,
                candidate_count = 1,
                match_status = 'UNIQUE',
                review_note = :reviewNote,
                reviewed_by = :userId,
                reviewed_at = CURRENT_TIMESTAMP,
                updated_by = :userId,
                row_version = row_version + 1
            WHERE id = :itemId
              AND batch_id = :batchId
              AND project_id = :projectId
              AND match_status = 'AMBIGUOUS'
              AND row_version = :rowVersion
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("candidateFileId", request.candidateFileId())
            .addValue("candidateFileIdsJson", toJson(List.of(request.candidateFileId())))
            .addValue("reviewNote", normalizeNote(request.note()))
            .addValue("userId", userId)
            .addValue("itemId", itemId)
            .addValue("batchId", batchId)
            .addValue("projectId", projectId)
            .addValue("rowVersion", request.rowVersion()));
        if (updated != 1) {
            throw new BusinessException(
                "STORAGE_RELOCATION_ITEM_VERSION_CONFLICT",
                "确认任务已更新，请刷新后重试。",
                HttpStatus.CONFLICT
            );
        }
        refreshBatchCounts(batchId, userId);
        auditLogApplicationService.record(
            projectId, MODULE_CODE, "storage.relocation.ambiguity.resolve",
            "STORAGE_RECONCILIATION_ITEM", String.valueOf(itemId), userId,
            Map.of(
                "batchId", batchId,
                "candidateFileId", request.candidateFileId(),
                "rowVersion", request.rowVersion() + 1
            )
        );
        refreshProjectNotification(projectId);
        return requireResponse(projectId, itemId);
    }

    @Transactional
    public void handleCompletedScan(NasScanCompletedEvent event) {
        if (event == null || !event.successful() || !event.completeMappingScan()
            || event.projectIds() == null || event.projectIds().size() != 1) {
            return;
        }
        Long projectId = event.projectIds().getFirst();
        governanceApplicationService.ensureSystemBatch(projectId);
        refreshProjectNotification(projectId);
    }

    @Transactional
    public void refreshAllNotifications() {
        List<Long> projectIds = jdbcTemplate.query("""
            SELECT DISTINCT item.project_id
            FROM data_storage_reconciliation_items item
            JOIN data_storage_reconciliation_batches batch
              ON batch.id = item.batch_id AND batch.deleted = 0 AND batch.status <> 'CANCELED'
            WHERE item.deleted = 0
              AND item.match_status = 'AMBIGUOUS'
            """, new MapSqlParameterSource(), (rs, rowNum) -> rs.getLong("project_id"));
        List<String> activePrefixes = new ArrayList<>();
        for (Long projectId : projectIds) {
            if (refreshProjectNotification(projectId) > 0) {
                activePrefixes.add(notificationPrefix(projectId));
            }
        }
        notificationApplicationService.resolveNotificationsExceptPrefixes(NOTIFICATION_ROOT, activePrefixes);
    }

    int refreshProjectNotification(Long projectId) {
        Long count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_storage_reconciliation_items item
            JOIN data_storage_reconciliation_batches batch
              ON batch.id = item.batch_id AND batch.deleted = 0 AND batch.status <> 'CANCELED'
            WHERE item.project_id = :projectId
              AND item.deleted = 0
              AND item.match_status = 'AMBIGUOUS'
              AND batch.id = (
                  SELECT MAX(latest.id)
                  FROM data_storage_reconciliation_batches latest
                  WHERE latest.project_id = :projectId
                    AND latest.deleted = 0
                    AND latest.status <> 'CANCELED'
              )
            """, new MapSqlParameterSource("projectId", projectId), Long.class);
        String prefix = notificationPrefix(projectId);
        long unresolved = count == null ? 0L : count;
        if (unresolved == 0) {
            notificationApplicationService.resolveNotificationsByCodePrefix(prefix);
            return 0;
        }
        int notified = notificationApplicationService.notifyProjectRoleUsers(
            projectId,
            PROJECT_ADMIN_ROLE,
            prefix,
            "FILE_RELOCATION_AMBIGUITY",
            "WARNING",
            "有文件位置需要确认",
            "巡检发现 " + unresolved + " 个改名或移动后的文件存在多个候选，请确认对应关系。",
            MODULE_CODE,
            "PROJECT",
            String.valueOf(projectId),
            "去确认",
            "/data-steward/quality?ambiguityProjectId=" + projectId
        );
        if (notified == 0) {
            notificationApplicationService.notifySuperAdmins(
                prefix + ":SUPERADMIN",
                "FILE_RELOCATION_AMBIGUITY",
                "WARNING",
                "有文件位置需要确认",
                "巡检发现 " + unresolved
                    + " 个改名或移动后的文件存在多个候选，且项目没有管理员，已回退通知超级管理员。",
                MODULE_CODE,
                "PROJECT",
                String.valueOf(projectId),
                "去确认",
                "/data-steward/quality?ambiguityProjectId=" + projectId
            );
        }
        return notified;
    }

    private AmbiguityItemRecord requireAmbiguityItem(Long projectId, Long batchId, Long itemId) {
        List<AmbiguityItemRecord> rows = jdbcTemplate.query("""
            SELECT item.source_file_id, item.candidate_file_ids_json, item.row_version
            FROM data_storage_reconciliation_items item
            JOIN data_storage_reconciliation_batches batch
              ON batch.id = item.batch_id AND batch.deleted = 0 AND batch.status <> 'CANCELED'
            WHERE item.id = :itemId
              AND item.batch_id = :batchId
              AND item.project_id = :projectId
              AND item.deleted = 0
              AND item.match_status = 'AMBIGUOUS'
              AND batch.id = (
                  SELECT MAX(latest.id)
                  FROM data_storage_reconciliation_batches latest
                  WHERE latest.project_id = :projectId
                    AND latest.deleted = 0
                    AND latest.status <> 'CANCELED'
              )
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("itemId", itemId)
            .addValue("batchId", batchId)
            .addValue("projectId", projectId),
            (rs, rowNum) -> new AmbiguityItemRecord(
                rs.getLong("source_file_id"),
                parseCandidateIds(rs.getString("candidate_file_ids_json")),
                rs.getLong("row_version")
            ));
        if (rows.isEmpty()) {
            throw new BusinessException(
                "STORAGE_RELOCATION_AMBIGUITY_NOT_FOUND",
                "文件位置确认任务不存在或已更新。",
                HttpStatus.NOT_FOUND
            );
        }
        return rows.getFirst();
    }

    private StorageRelocationAmbiguityPolicy.FileEvidence requireFileEvidence(Long fileId) {
        List<StorageRelocationAmbiguityPolicy.FileEvidence> rows = jdbcTemplate.query("""
            SELECT id, project_id, original_name, size_bytes, checksum, source_state, deleted
            FROM data_file_resources
            WHERE id = :fileId
            LIMIT 1
            """, new MapSqlParameterSource("fileId", fileId),
            (rs, rowNum) -> new StorageRelocationAmbiguityPolicy.FileEvidence(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getString("original_name"),
                rs.getLong("size_bytes"),
                rs.getString("checksum"),
                rs.getString("source_state"),
                rs.getInt("deleted") == 1
            ));
        if (rows.isEmpty()) {
            throw new BusinessException(
                "STORAGE_RELOCATION_CANDIDATE_INVALID",
                "候选文件已失效，请刷新后重试。",
                HttpStatus.CONFLICT
            );
        }
        return rows.getFirst();
    }

    private List<RelocationCandidateResponse> candidates(Long projectId, List<Long> candidateFileIds) {
        if (candidateFileIds.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT id, asset_uuid, original_name, size_bytes, logical_path, updated_at
            FROM data_file_resources
            WHERE project_id = :projectId
              AND id IN (:fileIds)
              AND deleted = 0
              AND source_state = 'SOURCE_ACTIVE'
            ORDER BY id
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileIds", candidateFileIds),
            (rs, rowNum) -> new RelocationCandidateResponse(
                rs.getLong("id"),
                rs.getString("asset_uuid"),
                rs.getString("original_name"),
                rs.getLong("size_bytes"),
                logicalDirectory(rs.getString("logical_path")),
                instant(rs.getTimestamp("updated_at"))
            ));
    }

    private RelocationAmbiguityItemResponse requireResponse(Long projectId, Long itemId) {
        List<AmbiguityRow> rows = jdbcTemplate.query("""
            SELECT item.batch_id, item.id AS item_id, item.project_id,
                   item.source_file_name, item.source_size_bytes, item.source_path_hint,
                   item.candidate_file_ids_json, item.row_version, item.updated_at
            FROM data_storage_reconciliation_items item
            WHERE item.id = :itemId AND item.project_id = :projectId AND item.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("itemId", itemId)
            .addValue("projectId", projectId),
            (rs, rowNum) -> new AmbiguityRow(
                rs.getLong("batch_id"),
                rs.getLong("item_id"),
                rs.getLong("project_id"),
                rs.getString("source_file_name"),
                rs.getLong("source_size_bytes"),
                rs.getString("source_path_hint"),
                parseCandidateIds(rs.getString("candidate_file_ids_json")),
                rs.getLong("row_version"),
                instant(rs.getTimestamp("updated_at"))
            ));
        if (rows.isEmpty()) {
            throw new BusinessException(
                "STORAGE_RELOCATION_AMBIGUITY_NOT_FOUND",
                "文件位置确认任务不存在。",
                HttpStatus.NOT_FOUND
            );
        }
        AmbiguityRow row = rows.getFirst();
        return new RelocationAmbiguityItemResponse(
            row.batchId(), row.itemId(), row.projectId(), row.sourceFileName(), row.sourceSizeBytes(),
            row.sourcePathHint(), candidates(projectId, row.candidateFileIds()),
            row.rowVersion(), row.updatedAt());
    }

    private void refreshBatchCounts(Long batchId, Long userId) {
        jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_batches batch
            SET batch.status = 'REVIEWING',
                batch.unique_count = (
                    SELECT COUNT(1) FROM data_storage_reconciliation_items item
                    WHERE item.batch_id = batch.id AND item.deleted = 0 AND item.match_status = 'UNIQUE'
                ),
                batch.ambiguous_count = (
                    SELECT COUNT(1) FROM data_storage_reconciliation_items item
                    WHERE item.batch_id = batch.id AND item.deleted = 0 AND item.match_status = 'AMBIGUOUS'
                ),
                batch.no_match_count = (
                    SELECT COUNT(1) FROM data_storage_reconciliation_items item
                    WHERE item.batch_id = batch.id AND item.deleted = 0 AND item.match_status = 'NO_MATCH'
                ),
                batch.updated_by = :userId,
                batch.row_version = batch.row_version + 1
            WHERE batch.id = :batchId AND batch.deleted = 0
            """, new MapSqlParameterSource().addValue("batchId", batchId).addValue("userId", userId));
    }

    private void requireProjectAdmin(Long userId, Long projectId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM core_users user
            JOIN core_projects project ON project.id = :projectId
              AND project.deleted = 0 AND project.status = 'ACTIVE'
            LEFT JOIN core_user_project_roles assignment
              ON assignment.user_id = user.id
              AND assignment.project_id = project.id
              AND assignment.deleted = 0
            LEFT JOIN core_roles role ON role.id = assignment.role_id AND role.deleted = 0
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
            """, new MapSqlParameterSource().addValue("userId", userId).addValue("projectId", projectId),
            Integer.class);
        if (count == null || count == 0) {
            throw new BusinessException(
                "STORAGE_RELOCATION_PROJECT_ADMIN_REQUIRED",
                "只有当前项目管理员可以确认文件位置。",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private List<Long> parseCandidateIds(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            List<Long> ids = new ArrayList<>();
            if (root.isArray()) {
                root.forEach(node -> {
                    if (node.canConvertToLong()) {
                        ids.add(node.asLong());
                    }
                });
            }
            return List.copyOf(ids);
        } catch (JsonProcessingException exception) {
            throw new BusinessException(
                "STORAGE_RELOCATION_EVIDENCE_INVALID",
                "文件位置证据已损坏，请重新巡检。",
                HttpStatus.CONFLICT
            );
        }
    }

    private String toJson(List<Long> values) {
        try {
            return objectMapper.writeValueAsString(values);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize relocation candidate ids", exception);
        }
    }

    private String normalizeNote(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        String normalized = note.trim();
        return normalized.length() <= 512 ? normalized : normalized.substring(0, 512);
    }

    private String logicalDirectory(String logicalPath) {
        if (logicalPath == null || logicalPath.isBlank()) {
            return "项目根目录";
        }
        String normalized = logicalPath.replace('\\', '/');
        int separator = normalized.lastIndexOf('/');
        return separator <= 0 ? "项目根目录" : normalized.substring(0, separator);
    }

    private String notificationPrefix(Long projectId) {
        return NOTIFICATION_ROOT + ":PROJECT:" + projectId;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private record AmbiguityRow(
        Long batchId,
        Long itemId,
        Long projectId,
        String sourceFileName,
        long sourceSizeBytes,
        String sourcePathHint,
        List<Long> candidateFileIds,
        long rowVersion,
        Instant updatedAt
    ) {
    }

    private record AmbiguityItemRecord(
        Long sourceFileId,
        List<Long> candidateFileIds,
        long rowVersion
    ) {
    }
}
