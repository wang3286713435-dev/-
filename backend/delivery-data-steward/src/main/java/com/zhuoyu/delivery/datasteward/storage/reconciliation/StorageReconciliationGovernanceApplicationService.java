package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationApplicationService.GovernanceCandidateEvidence;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationApplicationService.GovernanceEvidence;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.GovernanceBatchResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.GovernanceItemResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.GovernancePreviewResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageReconciliationGovernanceDtos.ReviewRequest;
import com.zhuoyu.delivery.shared.api.PageResponse;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StorageReconciliationGovernanceApplicationService {

    private static final String MODULE_CODE = "data-steward";
    private static final String SOURCE_UNREADABLE = "SOURCE_UNREADABLE";
    private static final String SOURCE_UNREADABLE_BLOCK_CODE = "SOURCE_UNREADABLE_REQUIRES_RECOVERY";
    private static final String REFERENCE_BLOCK_CODE = "BLOCKED_BY_REFERENCE";
    private static final Set<String> MATCH_STATUSES = Set.of("UNIQUE", "AMBIGUOUS", "NO_MATCH");
    private static final Set<String> REVIEW_STATUSES = Set.of(
        "PENDING", "REJECTED", "BLOCKED", "APPROVED", "RETIRED", "ROLLED_BACK");
    private static final Set<String> HISTORICAL_MISSING_SOURCE_STATES = Set.of(
        "SOURCE_MISSING_PENDING",
        "SOURCE_MISSING_CONFIRMED",
        "SOURCE_RELOCATED_CANDIDATE"
    );

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final StorageReconciliationApplicationService reconciliationService;
    private final AuditLogApplicationService auditLogApplicationService;
    private final ObjectMapper objectMapper;

    public StorageReconciliationGovernanceApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        StorageReconciliationApplicationService reconciliationService,
        AuditLogApplicationService auditLogApplicationService,
        ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.reconciliationService = reconciliationService;
        this.auditLogApplicationService = auditLogApplicationService;
        this.objectMapper = objectMapper;
    }

    public GovernancePreviewResponse preview(Long userId, Long projectId) {
        reconciliationService.requireSuperAdmin(userId);
        GovernanceEvidence evidence = reconciliationService.governanceEvidence(projectId);
        validateGovernanceEvidence(evidence);
        return new GovernancePreviewResponse(
            true, false, evidence.projectId(), evidence.projectCode(), evidence.projectName(),
            evidence.scan().sourceStateGateVersion(), evidence.scan().latestCompletedAt(),
            evidence.scan().status(), evidence.m3y2Eligible(), evidence.evidenceHash(),
            evidence.missingCandidateCount(), evidence.uniqueCandidateCount(),
            evidence.ambiguousCandidateCount(), evidence.noMatchCount(), evidence.blockedCount(),
            Instant.now()
        );
    }

    @Transactional
    public GovernanceBatchResponse create(Long userId, Long projectId, Boolean confirmed) {
        reconciliationService.requireSuperAdmin(userId);
        requireConfirmed(confirmed);
        GovernanceEvidence evidence = reconciliationService.governanceEvidence(projectId);
        validateGovernanceEvidence(evidence);
        return persistEvidence(userId, evidence);
    }

    @Transactional
    GovernanceBatchResponse ensureSystemBatch(Long projectId) {
        GovernanceEvidence evidence = reconciliationService.governanceEvidence(projectId);
        validateGovernanceEvidence(evidence);
        if (evidence.ambiguousCandidateCount() == 0) {
            return null;
        }
        return persistEvidence(requireSystemAdminId(), evidence);
    }

    private GovernanceBatchResponse persistEvidence(Long userId, GovernanceEvidence evidence) {
        Long projectId = evidence.projectId();
        GovernanceBatchResponse existing = findBatchByEvidence(projectId, evidence.evidenceHash());
        if (existing != null) {
            return existing;
        }

        Long batchId;
        try {
            batchId = insertBatch(userId, evidence);
            insertItems(userId, batchId, evidence);
        } catch (DuplicateKeyException exception) {
            GovernanceBatchResponse concurrent = findBatchByEvidence(projectId, evidence.evidenceHash());
            if (concurrent == null) {
                throw exception;
            }
            return concurrent;
        }

        auditLogApplicationService.record(
            projectId, MODULE_CODE, "storage.reconciliation.governance.create",
            "STORAGE_RECONCILIATION_BATCH", String.valueOf(batchId), userId,
            Map.of(
                "evidenceHash", evidence.evidenceHash(),
                "totalCount", evidence.missingCandidateCount(),
                "uniqueCount", evidence.uniqueCandidateCount(),
                "ambiguousCount", evidence.ambiguousCandidateCount(),
                "noMatchCount", evidence.noMatchCount(),
                "blockedCount", evidence.blockedCount()
            )
        );
        return requireBatch(batchId);
    }

    public List<GovernanceBatchResponse> list(Long userId, Long projectId) {
        reconciliationService.requireSuperAdmin(userId);
        return jdbcTemplate.query(batchSelect() + """
            WHERE batch.project_id = :projectId AND batch.deleted = 0
            ORDER BY batch.id DESC
            LIMIT 100
            """, new MapSqlParameterSource("projectId", projectId),
            StorageReconciliationGovernanceApplicationService::mapBatch);
    }

    public GovernanceBatchResponse get(Long userId, Long batchId) {
        reconciliationService.requireSuperAdmin(userId);
        return requireBatch(batchId);
    }

    public PageResponse<GovernanceItemResponse> items(
        Long userId,
        Long batchId,
        String matchStatus,
        String reviewStatus,
        Boolean blockedOnly,
        Integer pageNo,
        Integer pageSize
    ) {
        reconciliationService.requireSuperAdmin(userId);
        requireBatchRecord(batchId);
        String normalizedMatch = normalizeFilter(matchStatus, MATCH_STATUSES, "匹配状态不受支持");
        String normalizedReview = normalizeFilter(reviewStatus, REVIEW_STATUSES, "复核状态不受支持");
        int safePage = pageNo == null ? 1 : Math.max(1, pageNo);
        int safeSize = pageSize == null ? 20 : Math.max(1, Math.min(200, pageSize));
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE item.batch_id = :batchId AND item.deleted = 0");
        MapSqlParameterSource params = new MapSqlParameterSource("batchId", batchId)
            .addValue("limit", safeSize)
            .addValue("offset", offset);
        if (normalizedMatch != null) {
            where.append(" AND item.match_status = :matchStatus");
            params.addValue("matchStatus", normalizedMatch);
        }
        if (normalizedReview != null) {
            where.append(" AND item.review_status = :reviewStatus");
            params.addValue("reviewStatus", normalizedReview);
        }
        if (Boolean.TRUE.equals(blockedOnly)) {
            where.append(" AND item.block_code IS NOT NULL");
        }

        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(1) FROM data_storage_reconciliation_items item" + where,
            params, Long.class);
        List<GovernanceItemResponse> rows = jdbcTemplate.query(
            itemSelect() + where + " ORDER BY item.id LIMIT :limit OFFSET :offset",
            params, this::mapItem);
        return new PageResponse<>(rows, safePage, safeSize, total == null ? 0 : total);
    }

    @Transactional
    public GovernanceItemResponse review(Long userId, Long batchId, Long itemId, ReviewRequest request) {
        reconciliationService.requireSuperAdmin(userId);
        requireConfirmed(request == null ? null : request.confirmed());
        String requestedStatus = request == null || request.reviewStatus() == null
            ? "" : request.reviewStatus().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PENDING", "REJECTED", "APPROVED").contains(requestedStatus)) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_REVIEW_STATUS_INVALID",
                "复核状态只允许确认重复、标记不处理或恢复待复核。",
                HttpStatus.BAD_REQUEST
            );
        }
        ItemRecord item = requireItemRecord(batchId, itemId);
        BatchRecord batch = requireBatchRecord(batchId);
        if ("CANCELED".equals(batch.status())) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_BATCH_CANCELED", "已取消的草案不能继续复核。", HttpStatus.CONFLICT);
        }
        if (request.rowVersion() == null || request.rowVersion() != item.rowVersion()) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_ITEM_VERSION_CONFLICT",
                "草案条目已更新，请刷新后重试。",
                HttpStatus.CONFLICT
            );
        }
        if ("PENDING".equals(requestedStatus)
            && (item.blockCode() != null || SOURCE_UNREADABLE.equals(item.sourceStateBefore()))) {
            String message = SOURCE_UNREADABLE.equals(item.sourceStateBefore())
                ? "源文件当前不可读，必须先恢复可读并重新扫描，不能恢复为普通待复核状态。"
                : "该条目仍有业务引用，不能恢复为普通待复核状态。";
            throw new BusinessException(
                "STORAGE_RECONCILIATION_ITEM_BLOCKED",
                message,
                HttpStatus.CONFLICT
            );
        }
        if ("APPROVED".equals(requestedStatus)) {
            long referenceCount = item.ownershipReferenceCount()
                + item.deliveryReferenceCount()
                + item.modelReferenceCount()
                + item.activeObjectVersionCount();
            referenceCount += liveReferenceCount(item.sourceFileId());
            String blockReason = StorageReconciliationSoftRetirementPolicy.approvalBlockReason(
                item.matchStatus(), item.candidateCount(), item.blockCode(), referenceCount,
                item.sourceStateBefore());
            if (blockReason != null) {
                throw new BusinessException(
                    "STORAGE_RECONCILIATION_ITEM_NOT_APPROVABLE",
                    approvalBlockMessage(blockReason),
                    HttpStatus.CONFLICT
                );
            }
        }
        String note = normalizeNote(request.note());
        int updated = jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_items
            SET review_status = :reviewStatus,
                review_note = :reviewNote,
                reviewed_by = :userId,
                reviewed_at = CURRENT_TIMESTAMP,
                updated_by = :userId,
                row_version = row_version + 1
            WHERE id = :itemId
              AND batch_id = :batchId
              AND row_version = :rowVersion
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("reviewStatus", requestedStatus)
            .addValue("reviewNote", note)
            .addValue("userId", userId)
            .addValue("itemId", itemId)
            .addValue("batchId", batchId)
            .addValue("rowVersion", request.rowVersion()));
        if (updated != 1) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_ITEM_VERSION_CONFLICT",
                "草案条目已更新，请刷新后重试。",
                HttpStatus.CONFLICT
            );
        }
        jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_batches
            SET status = 'REVIEWING', updated_by = :userId, row_version = row_version + 1
            WHERE id = :batchId AND status <> 'CANCELED' AND deleted = 0
            """, new MapSqlParameterSource().addValue("userId", userId).addValue("batchId", batchId));
        auditLogApplicationService.record(
            batch.projectId(), MODULE_CODE, "storage.reconciliation.governance.review",
            "STORAGE_RECONCILIATION_ITEM", String.valueOf(itemId), userId,
            Map.of("batchId", batchId, "reviewStatus", requestedStatus, "rowVersion", request.rowVersion() + 1)
        );
        return requireItem(itemId);
    }

    @Transactional
    public GovernanceBatchResponse cancel(Long userId, Long batchId, Boolean confirmed) {
        reconciliationService.requireSuperAdmin(userId);
        requireConfirmed(confirmed);
        BatchRecord batch = requireBatchRecord(batchId);
        jdbcTemplate.update("""
            UPDATE data_storage_reconciliation_batches
            SET status = 'CANCELED', updated_by = :userId, row_version = row_version + 1
            WHERE id = :batchId AND deleted = 0
            """, new MapSqlParameterSource().addValue("userId", userId).addValue("batchId", batchId));
        auditLogApplicationService.record(
            batch.projectId(), MODULE_CODE, "storage.reconciliation.governance.cancel",
            "STORAGE_RECONCILIATION_BATCH", String.valueOf(batchId), userId,
            Map.of("status", "CANCELED")
        );
        return requireBatch(batchId);
    }

    private void validateGovernanceEvidence(GovernanceEvidence evidence) {
        if (!evidence.m3y2Eligible()) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_GATE_NOT_READY",
                "项目尚未通过完整扫描门禁，不能生成历史台账治理草案。",
                HttpStatus.CONFLICT
            );
        }
        for (GovernanceCandidateEvidence item : evidence.items()) {
            if (!SOURCE_UNREADABLE.equals(item.sourceStateBefore())
                && !HISTORICAL_MISSING_SOURCE_STATES.contains(item.sourceStateBefore())) {
                throw new BusinessException(
                    "STORAGE_RECONCILIATION_SOURCE_STATE_STALE",
                    "来源状态与扫描证据不一致，请先刷新项目巡检证据。",
                    HttpStatus.CONFLICT
                );
            }
        }
    }

    private Long insertBatch(Long userId, GovernanceEvidence evidence) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_storage_reconciliation_batches (
                project_id, scan_gate_version, scan_completed_at, evidence_hash, status,
                total_count, unique_count, ambiguous_count, no_match_count, blocked_count,
                created_by, updated_by
            ) VALUES (
                :projectId, :scanGateVersion, :scanCompletedAt, :evidenceHash, 'DRAFT',
                :totalCount, :uniqueCount, :ambiguousCount, :noMatchCount, :blockedCount,
                :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", evidence.projectId())
            .addValue("scanGateVersion", evidence.scan().sourceStateGateVersion())
            .addValue("scanCompletedAt", evidence.scan().latestCompletedAt())
            .addValue("evidenceHash", evidence.evidenceHash())
            .addValue("totalCount", evidence.missingCandidateCount())
            .addValue("uniqueCount", evidence.uniqueCandidateCount())
            .addValue("ambiguousCount", evidence.ambiguousCandidateCount())
            .addValue("noMatchCount", evidence.noMatchCount())
            .addValue("blockedCount", evidence.blockedCount())
            .addValue("userId", userId), keyHolder, new String[]{"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Failed to create reconciliation governance batch");
        }
        return key.longValue();
    }

    private void insertItems(Long userId, Long batchId, GovernanceEvidence evidence) {
        List<MapSqlParameterSource> rows = evidence.items().stream().map(item -> {
            String blockCode = governanceBlockCode(item);
            boolean blocked = blockCode != null;
            Long candidateFileId = "UNIQUE".equals(item.matchStatus()) && item.candidateFileIds().size() == 1
                ? item.candidateFileIds().getFirst() : null;
            return new MapSqlParameterSource()
                .addValue("batchId", batchId)
                .addValue("projectId", evidence.projectId())
                .addValue("sourceFileId", item.sourceFileId())
                .addValue("candidateFileId", candidateFileId)
                .addValue("candidateFileIdsJson", toJson(item.candidateFileIds()))
                .addValue("candidateCount", item.candidateFileIds().size())
                .addValue("sourceAssetUuid", item.sourceAssetUuid())
                .addValue("sourceFileName", item.sourceFileName())
                .addValue("sourceSizeBytes", item.sourceSizeBytes())
                .addValue("sourcePathHint", item.sourcePathHint())
                .addValue("sourcePathDigest", item.sourcePathDigest())
                .addValue("matchStatus", item.matchStatus())
                .addValue("reviewStatus", blocked ? "BLOCKED" : "PENDING")
                .addValue("blockCode", blockCode)
                .addValue("ownershipCount", item.references().ownershipCount())
                .addValue("deliveryCount", item.references().deliveryBindingCount())
                .addValue("modelCount", item.references().modelIntegrationCount())
                .addValue("versionCount", item.references().activeObjectVersionCount())
                .addValue("sourceStateBefore", item.sourceStateBefore())
                .addValue("evidenceHash", item.evidenceHash())
                .addValue("userId", userId);
        }).toList();
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate("""
            INSERT INTO data_storage_reconciliation_items (
                batch_id, project_id, source_file_id, candidate_file_id,
                candidate_file_ids_json, candidate_count, source_asset_uuid,
                source_file_name, source_size_bytes, source_path_hint, source_path_digest,
                match_status, review_status, block_code,
                ownership_reference_count, delivery_reference_count,
                model_reference_count, active_object_version_count,
                source_state_before, evidence_hash, created_by, updated_by
            ) VALUES (
                :batchId, :projectId, :sourceFileId, :candidateFileId,
                :candidateFileIdsJson, :candidateCount, :sourceAssetUuid,
                :sourceFileName, :sourceSizeBytes, :sourcePathHint, :sourcePathDigest,
                :matchStatus, :reviewStatus, :blockCode,
                :ownershipCount, :deliveryCount, :modelCount, :versionCount,
                :sourceStateBefore, :evidenceHash, :userId, :userId
            )
            """, rows.toArray(MapSqlParameterSource[]::new));
    }

    private String governanceBlockCode(GovernanceCandidateEvidence item) {
        if (SOURCE_UNREADABLE.equals(item.sourceStateBefore())) {
            return SOURCE_UNREADABLE_BLOCK_CODE;
        }
        return item.references().anyReferenceCount() > 0 ? REFERENCE_BLOCK_CODE : null;
    }

    private GovernanceBatchResponse findBatchByEvidence(Long projectId, String evidenceHash) {
        List<GovernanceBatchResponse> rows = jdbcTemplate.query(batchSelect() + """
            WHERE batch.project_id = :projectId
              AND batch.evidence_hash = :evidenceHash
              AND batch.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("evidenceHash", evidenceHash),
            StorageReconciliationGovernanceApplicationService::mapBatch);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private GovernanceBatchResponse requireBatch(Long batchId) {
        List<GovernanceBatchResponse> rows = jdbcTemplate.query(batchSelect() + """
            WHERE batch.id = :batchId AND batch.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("batchId", batchId),
            StorageReconciliationGovernanceApplicationService::mapBatch);
        if (rows.isEmpty()) {
            throw notFound("治理草案不存在");
        }
        return rows.getFirst();
    }

    private BatchRecord requireBatchRecord(Long batchId) {
        List<BatchRecord> rows = jdbcTemplate.query("""
            SELECT id, project_id, status, row_version
            FROM data_storage_reconciliation_batches
            WHERE id = :batchId AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("batchId", batchId),
            (rs, rowNum) -> new BatchRecord(
                rs.getLong("id"), rs.getLong("project_id"), rs.getString("status"),
                rs.getLong("row_version")));
        if (rows.isEmpty()) {
            throw notFound("治理草案不存在");
        }
        return rows.getFirst();
    }

    private ItemRecord requireItemRecord(Long batchId, Long itemId) {
        List<ItemRecord> rows = jdbcTemplate.query("""
            SELECT id, batch_id, project_id, source_file_id, match_status, candidate_count,
                   review_status, block_code, ownership_reference_count,
                   delivery_reference_count, model_reference_count,
                   active_object_version_count, source_state_before, row_version
            FROM data_storage_reconciliation_items
            WHERE id = :itemId AND batch_id = :batchId AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource().addValue("itemId", itemId).addValue("batchId", batchId),
            (rs, rowNum) -> new ItemRecord(
                rs.getLong("id"), rs.getLong("batch_id"), rs.getLong("project_id"),
                rs.getLong("source_file_id"),
                rs.getString("match_status"), rs.getInt("candidate_count"),
                rs.getString("review_status"), rs.getString("block_code"),
                rs.getLong("ownership_reference_count"), rs.getLong("delivery_reference_count"),
                rs.getLong("model_reference_count"), rs.getLong("active_object_version_count"),
                rs.getString("source_state_before"), rs.getLong("row_version")));
        if (rows.isEmpty()) {
            throw notFound("治理草案条目不存在");
        }
        return rows.getFirst();
    }

    private GovernanceItemResponse requireItem(Long itemId) {
        List<GovernanceItemResponse> rows = jdbcTemplate.query(itemSelect() + """
            WHERE item.id = :itemId AND item.deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("itemId", itemId), this::mapItem);
        if (rows.isEmpty()) {
            throw notFound("治理草案条目不存在");
        }
        return rows.getFirst();
    }

    private static String batchSelect() {
        return """
            SELECT batch.id, batch.project_id, project.code AS project_code,
                   project.name AS project_name, batch.scan_gate_version,
                   batch.scan_completed_at, batch.evidence_hash, batch.status,
                   batch.total_count, batch.unique_count, batch.ambiguous_count,
                   batch.no_match_count, batch.blocked_count, batch.row_version, batch.created_by,
                   batch.updated_by, batch.created_at, batch.updated_at
            FROM data_storage_reconciliation_batches batch
            JOIN core_projects project ON project.id = batch.project_id
            """;
    }

    private static String itemSelect() {
        return """
            SELECT item.id, item.batch_id, item.project_id, item.source_file_id,
                   item.source_asset_uuid, item.source_file_name, item.source_size_bytes,
                   item.source_path_hint, item.source_path_digest, item.candidate_file_id,
                   candidate.asset_uuid AS candidate_asset_uuid,
                   candidate.original_name AS candidate_file_name,
                   candidate.size_bytes AS candidate_size_bytes,
                   item.candidate_file_ids_json, item.candidate_count,
                   item.match_status, item.review_status, item.block_code,
                   item.ownership_reference_count, item.delivery_reference_count,
                   item.model_reference_count, item.active_object_version_count,
                   item.source_state_before, item.evidence_hash, item.review_note,
                   item.reviewed_by, item.reviewed_at, item.row_version,
                   item.created_at, item.updated_at
            FROM data_storage_reconciliation_items item
            LEFT JOIN data_file_resources candidate ON candidate.id = item.candidate_file_id
            """;
    }

    private static GovernanceBatchResponse mapBatch(ResultSet rs, int rowNum) throws SQLException {
        return new GovernanceBatchResponse(
            rs.getLong("id"), rs.getLong("project_id"), rs.getString("project_code"),
            rs.getString("project_name"), rs.getString("scan_gate_version"),
            instant(rs, "scan_completed_at"), rs.getString("evidence_hash"), rs.getString("status"),
            rs.getLong("total_count"), rs.getLong("unique_count"), rs.getLong("ambiguous_count"),
            rs.getLong("no_match_count"), rs.getLong("blocked_count"), rs.getLong("row_version"),
            nullableLong(rs, "created_by"),
            nullableLong(rs, "updated_by"), instant(rs, "created_at"), instant(rs, "updated_at")
        );
    }

    private GovernanceItemResponse mapItem(ResultSet rs, int rowNum) throws SQLException {
        return new GovernanceItemResponse(
            rs.getLong("id"), rs.getLong("batch_id"), rs.getLong("project_id"),
            rs.getLong("source_file_id"), rs.getString("source_asset_uuid"),
            rs.getString("source_file_name"), rs.getLong("source_size_bytes"),
            rs.getString("source_path_hint"), rs.getString("source_path_digest"),
            nullableLong(rs, "candidate_file_id"), rs.getString("candidate_asset_uuid"),
            rs.getString("candidate_file_name"), nullableLong(rs, "candidate_size_bytes"),
            parseCandidateIds(rs.getString("candidate_file_ids_json")), rs.getInt("candidate_count"),
            rs.getString("match_status"), rs.getString("review_status"), rs.getString("block_code"),
            rs.getLong("ownership_reference_count"), rs.getLong("delivery_reference_count"),
            rs.getLong("model_reference_count"), rs.getLong("active_object_version_count"),
            rs.getString("source_state_before"), rs.getString("evidence_hash"),
            rs.getString("review_note"), nullableLong(rs, "reviewed_by"), instant(rs, "reviewed_at"),
            rs.getLong("row_version"), instant(rs, "created_at"), instant(rs, "updated_at")
        );
    }

    private List<Long> parseCandidateIds(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            List<Long> ids = new ArrayList<>();
            if (root.isArray()) {
                root.forEach(node -> ids.add(node.asLong()));
            }
            return List.copyOf(ids);
        } catch (JsonProcessingException exception) {
            return List.of();
        }
    }

    private String toJson(List<Long> values) {
        try {
            return objectMapper.writeValueAsString(values);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize candidate file ids", exception);
        }
    }

    private void requireConfirmed(Boolean confirmed) {
        if (!Boolean.TRUE.equals(confirmed)) {
            throw new BusinessException(
                "CONFIRMATION_REQUIRED", "请确认后再执行治理草案操作。", HttpStatus.BAD_REQUEST);
        }
    }

    private String normalizeFilter(String value, Set<String> allowed, String message) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new BusinessException("STORAGE_RECONCILIATION_FILTER_INVALID", message, HttpStatus.BAD_REQUEST);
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

    private BusinessException notFound(String message) {
        return new BusinessException("STORAGE_RECONCILIATION_DRAFT_NOT_FOUND", message, HttpStatus.NOT_FOUND);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private String approvalBlockMessage(String blockReason) {
        return switch (blockReason) {
            case "ITEM_BLOCKED" -> "该条目仍有业务引用或治理阻塞，不能确认重复。";
            case "MATCH_NOT_UNIQUE" -> "只有唯一候选的条目才能确认重复。";
            case "SOURCE_UNREADABLE" -> "源文件当前不可读，必须先恢复并重新扫描。";
            default -> "源文件缺失状态尚未确认，不能进入软退役。";
        };
    }

    private long liveReferenceCount(Long fileId) {
        MapSqlParameterSource params = new MapSqlParameterSource("fileId", fileId);
        return count("""
            SELECT COUNT(1) FROM data_file_ownership_assignments
            WHERE file_id = :fileId AND deleted = 0
            """, params)
            + count("""
                SELECT COUNT(1) FROM work_delivery_bindings
                WHERE file_resource_id = :fileId AND deleted = 0
                """, params)
            + count("""
                SELECT COUNT(1) FROM data_model_integrations
                WHERE model_file_id = :fileId AND deleted = 0
                """, params)
            + count("""
                SELECT COUNT(1) FROM data_file_object_versions
                WHERE file_id = :fileId AND active = 1 AND deleted = 0
                """, params);
    }

    private long count(String sql, MapSqlParameterSource params) {
        Long value = jdbcTemplate.queryForObject(sql, params, Long.class);
        return value == null ? 0 : value;
    }

    private Long requireSystemAdminId() {
        List<Long> rows = jdbcTemplate.query("""
            SELECT DISTINCT employee.id
            FROM core_users employee
            JOIN core_user_system_roles assignment
              ON assignment.user_id = employee.id
             AND assignment.deleted = 0
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.code = 'SUPER_ADMIN'
             AND role.deleted = 0
            WHERE employee.deleted = 0
              AND employee.status = 'ACTIVE'
            ORDER BY employee.id
            LIMIT 1
            """, new MapSqlParameterSource(), (rs, rowNum) -> rs.getLong("id"));
        if (rows.isEmpty()) {
            throw new BusinessException(
                "STORAGE_RECONCILIATION_SYSTEM_ADMIN_MISSING",
                "平台管理员账号不可用，暂时无法生成文件位置确认任务。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        return rows.getFirst();
    }

    private record BatchRecord(Long id, Long projectId, String status, long rowVersion) {
    }

    private record ItemRecord(
        Long id,
        Long batchId,
        Long projectId,
        Long sourceFileId,
        String matchStatus,
        int candidateCount,
        String reviewStatus,
        String blockCode,
        long ownershipReferenceCount,
        long deliveryReferenceCount,
        long modelReferenceCount,
        long activeObjectVersionCount,
        String sourceStateBefore,
        long rowVersion
    ) {
    }
}
