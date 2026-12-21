package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ResumableUploadSessionRepository {
    private static final String IFC_SCAN_BINDING = """
        SHA2(CONCAT_WS(CHAR(0), o.id, o.bucket, o.object_key, o.exact_source_pin,
            LOWER(TRIM(o.checksum)), o.size_bytes), 256)
        """;

    private static final int MAX_READ_ROWS = ResumableUploadPolicy.MAX_BATCH_FILE_COUNT + Math.toIntExact(
        (ResumableUploadPolicy.MAX_BATCH_SIZE_BYTES + ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES - 1)
            / ResumableUploadPolicy.DEFAULT_CHUNK_SIZE_BYTES
    );

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ResumableUploadSessionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public PreparedSession createOrFind(CreateSession command) {
        StoredSession existing = findByIdempotency(command.projectId(), command.userId(), command.idempotencyKey(), true);
        if (existing != null) {
            return requireSameRequest(existing, command);
        }
        try {
            insertSession(command);
            List<PreparedEntry> entries = new ArrayList<>();
            for (int index = 0; index < command.entries().size(); index++) {
                entries.add(insertEntry(command.id(), index + 1, command.entries().get(index)));
            }
            return new PreparedSession(command.id(), command.projectId(), command.userId(), "PREPARED",
                command.expiresAt(), List.copyOf(entries));
        } catch (DuplicateKeyException exception) {
            existing = findByIdempotency(command.projectId(), command.userId(), command.idempotencyKey(), true);
            if (existing == null) {
                throw exception;
            }
            return requireSameRequest(existing, command);
        }
    }

    public PartTarget requirePartTarget(Long projectId, Long userId, String sessionId, Long entryId) {
        return queryPartTarget(projectId, userId, sessionId, entryId, false);
    }

    public Long requireEntryId(Long projectId, Long userId, String sessionId, int entryOrdinal) {
        List<Long> entries = jdbcTemplate.queryForList("""
            SELECT entry.id
            FROM data_file_upload_sessions session
            JOIN data_file_upload_entries entry ON entry.session_id = session.id
            WHERE session.id = :sessionId
              AND session.project_id = :projectId
              AND session.user_id = :userId
              AND entry.entry_ordinal = :entryOrdinal
            LIMIT 2
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("sessionId", sessionId)
            .addValue("entryOrdinal", entryOrdinal), Long.class);
        if (entries.size() != 1) {
            throw new BusinessException(
                "UPLOAD_ENTRY_NOT_FOUND", "上传文件不存在或不属于当前项目", HttpStatus.NOT_FOUND
            );
        }
        return entries.getFirst();
    }

    @Transactional
    public void bindVersionTarget(
        Long projectId,
        Long userId,
        String sessionId,
        int entryOrdinal,
        Long targetFileId,
        long expectedFileRowVersion
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries entry
            JOIN data_file_upload_sessions session ON session.id = entry.session_id
            JOIN data_file_resources file
              ON file.id = :targetFileId
             AND file.project_id = session.project_id
            SET entry.target_file_id = file.id,
                entry.expected_target_file_row_version = :expectedFileRowVersion,
                entry.upload_intent = 'CREATE_REVISION',
                entry.conflict_action = 'OVERWRITE',
                entry.row_version = entry.row_version + 1
            WHERE session.id = :sessionId
              AND session.project_id = :projectId
              AND session.user_id = :userId
              AND session.status = 'PREPARED'
              AND entry.entry_ordinal = :entryOrdinal
              AND entry.state = 'PREPARED'
              AND entry.target_file_id IS NULL
              AND entry.target_directory_id = file.logical_directory_id
              AND entry.original_name = file.original_name
              AND file.deleted = 0
              AND file.process_status <> 'QUARANTINED'
              AND UPPER(file.file_kind) <> 'MODEL'
              AND file.row_version = :expectedFileRowVersion
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("sessionId", sessionId)
            .addValue("entryOrdinal", entryOrdinal)
            .addValue("targetFileId", targetFileId)
            .addValue("expectedFileRowVersion", expectedFileRowVersion));
        if (updated == 1 || sameVersionTarget(
            projectId, userId, sessionId, entryOrdinal, targetFileId,
            expectedFileRowVersion
        )) {
            return;
        }
        throw new BusinessException(
            "FILE_VERSION_UPLOAD_TARGET_CHANGED",
            "文件版本上传目标已变化，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    public SessionSnapshot readSession(Long projectId, Long userId, String sessionId) {
        // One statement gives the declaration and receipts the same MVCC snapshot without locking writers.
        return jdbcTemplate.query("""
            SELECT session.id AS session_id, session.project_id, session.status AS session_status, session.expires_at,
                   entry.id AS entry_id, entry.entry_ordinal, entry.target_directory_id, entry.requested_relative_path,
                   entry.original_name, entry.declared_content_type, entry.declared_size_bytes, entry.declared_checksum,
                   entry.chunk_size_bytes, entry.part_count, entry.state AS entry_state,
                   part.part_number, part.size_bytes AS part_size_bytes, part.checksum AS part_checksum
            FROM data_file_upload_sessions session
            LEFT JOIN data_file_upload_entries entry ON entry.session_id = session.id
            LEFT JOIN data_file_upload_parts part ON part.entry_id = entry.id AND part.status = 'STORED'
            WHERE session.id = :sessionId AND session.project_id = :projectId AND session.user_id = :userId
            ORDER BY entry.entry_ordinal, part.part_number
            LIMIT :rowLimit
            """, new MapSqlParameterSource("sessionId", sessionId).addValue("projectId", projectId)
                .addValue("userId", userId).addValue("rowLimit", MAX_READ_ROWS + 1), rows -> {
                if (!rows.next()) throw new BusinessException(
                    "UPLOAD_SESSION_NOT_FOUND", "上传会话不存在或不属于当前项目", HttpStatus.NOT_FOUND
                );
                String id = rows.getString("session_id");
                Long project = rows.getLong("project_id");
                String state = rows.getString("session_status");
                Instant expiresAt = rows.getTimestamp("expires_at").toInstant();
                var entries = new LinkedHashMap<Long, PreparedEntry>();
                var parts = new LinkedHashMap<Long, List<ReceivedPartSnapshot>>();
                int count = 0;
                do {
                    if (++count > MAX_READ_ROWS) throw new BusinessException(
                        "UPLOAD_BATCH_LIMIT_EXCEEDED", "上传会话记录超过允许的读取范围", HttpStatus.CONFLICT
                    );
                    Long entryId = rows.getObject("entry_id", Long.class);
                    if (entryId == null) continue;
                    if (!entries.containsKey(entryId)) {
                        entries.put(entryId, new PreparedEntry(entryId, rows.getInt("entry_ordinal"),
                            rows.getLong("target_directory_id"), rows.getString("requested_relative_path"),
                            rows.getString("original_name"), rows.getString("declared_content_type"),
                            rows.getLong("declared_size_bytes"), rows.getString("declared_checksum"),
                            rows.getLong("chunk_size_bytes"), rows.getInt("part_count"), rows.getString("entry_state")));
                        parts.put(entryId, new ArrayList<>());
                    }
                    Integer number = rows.getObject("part_number", Integer.class);
                    if (number != null) parts.get(entryId).add(new ReceivedPartSnapshot(
                        number, rows.getLong("part_size_bytes"), rows.getString("part_checksum")));
                } while (rows.next());
                return new SessionSnapshot(id, project, state, expiresAt, entries.values().stream().map(entry -> {
                    var received = List.copyOf(parts.get(entry.entryId()));
                    return new SessionEntrySnapshot(entry, received.stream().map(ReceivedPartSnapshot::partNumber).toList(), received);
                }).toList());
            });
    }

    @Transactional
    public String changeSessionState(
        Long projectId,
        Long userId,
        String sessionId,
        String requestedState,
        Instant now
    ) {
        StoredSession session = findById(projectId, userId, sessionId, true);
        return switch (requestedState) {
            case "PAUSED" -> pause(session, now);
            case "UPLOADING" -> resume(session, now);
            case "CANCELLED" -> cancel(session, now);
            default -> throw new BusinessException("UPLOAD_SESSION_STATE_INVALID", "上传会话状态无效", HttpStatus.BAD_REQUEST);
        };
    }

    @Transactional
    public FinalizationClaim claimForVerification(
        Long projectId,
        Long userId,
        String sessionId,
        Long entryId,
        Instant now
    ) {
        FinalizationTarget target = queryFinalizationTarget(projectId, userId, sessionId, entryId, true);
        if (!target.expiresAt().isAfter(now)) {
            throw new BusinessException("UPLOAD_SESSION_EXPIRED", "上传会话已过期", HttpStatus.GONE);
        }
        if (!("PREPARED".equals(target.sessionStatus()) || "UPLOADING".equals(target.sessionStatus()))
            || !("UPLOADING".equals(target.entryState()) || "RETRYING".equals(target.entryState()))) {
            throw new BusinessException("UPLOAD_ENTRY_NOT_FINALIZABLE", "当前上传文件不能完成", HttpStatus.CONFLICT);
        }
        List<StorageService.ResumableUploadPartReference> parts = listStoredParts(target.entryId());
        requireCompleteParts(target, parts);
        jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET state = 'VERIFYING', row_version = row_version + 1
            WHERE id = :entryId
              AND state IN ('UPLOADING', 'RETRYING')
            """, new MapSqlParameterSource("entryId", target.entryId()));
        return new FinalizationClaim(target, List.copyOf(parts));
    }

    @Transactional
    public ComposedObjectReceipt recordComposedObject(
        FinalizationClaim expected,
        StorageService.ObjectWriteResult object,
        Instant now
    ) {
        FinalizationTarget target = queryFinalizationTarget(
            expected.target().projectId(), expected.target().userId(), expected.target().sessionId(),
            expected.target().entryId(), true
        );
        if (!sameFinalizationScope(expected.target(), target)) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        if (!target.expiresAt().isAfter(now) || !"VERIFYING".equals(target.entryState())) {
            throw new BusinessException("UPLOAD_ENTRY_NOT_FINALIZABLE", "当前上传文件不能完成", HttpStatus.CONFLICT);
        }
        Long storageObjectId = insertStorageObject(object, target.userId());
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET staging_storage_object_id = :storageObjectId,
                state = 'SCANNING',
                row_version = row_version + 1
            WHERE id = :entryId
              AND state = 'VERIFYING'
              AND staging_storage_object_id IS NULL
            """, new MapSqlParameterSource()
            .addValue("entryId", target.entryId())
            .addValue("storageObjectId", storageObjectId));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        scheduleConsumedPartCleanup(target.sessionId(), target.entryId());
        return new ComposedObjectReceipt(storageObjectId, "SCANNING");
    }

    @Transactional
    public String markScanPassed(FinalizationClaim expected, Long storageObjectId, Instant now) {
        return markScanPassed(expected, storageObjectId, now, null);
    }

    @Transactional
    public String markScanPassed(FinalizationClaim expected, Long storageObjectId, Instant now, String detectedContentType) {
        if (storageObjectId == null || storageObjectId <= 0) {
            throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "待扫描对象状态无效", HttpStatus.CONFLICT);
        }
        FinalizationTarget target = queryFinalizationTarget(
            expected.target().projectId(), expected.target().userId(), expected.target().sessionId(),
            expected.target().entryId(), true
        );
        if (!sameFinalizationScope(expected.target(), target) || !target.expiresAt().isAfter(now)
            || !"SCANNING".equals(target.entryState())) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        Integer objectCount = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND source_provider = 'RESUMABLE_UPLOAD'
              AND storage_state = 'OBJECT_STORED'
              AND deleted = 0
            """, new MapSqlParameterSource("storageObjectId", storageObjectId), Integer.class);
        if (objectCount == null || objectCount != 1) {
            throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "待扫描对象状态无效", HttpStatus.CONFLICT);
        }
        if (detectedContentType != null) {
            if (!java.util.Set.of("application/ifc", "model/obj").contains(detectedContentType)) {
                throw new BusinessException("UPLOAD_MODEL_CONTENT_MISMATCH", "模型内容类型无效", HttpStatus.CONFLICT);
            }
            int normalized = jdbcTemplate.update("""
                UPDATE data_storage_objects SET content_type=:contentType, updated_by=:userId
                WHERE id=:storageObjectId AND source_provider='RESUMABLE_UPLOAD'
                    AND storage_state='OBJECT_STORED' AND deleted=0
                """, new MapSqlParameterSource("contentType", detectedContentType)
                .addValue("userId", target.userId()).addValue("storageObjectId", storageObjectId));
            if (normalized != 1) throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传对象状态已变化", HttpStatus.CONFLICT);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET state = 'COMMITTING', row_version = row_version + 1
            WHERE id = :entryId
              AND staging_storage_object_id = :storageObjectId
              AND state = 'SCANNING'
            """, new MapSqlParameterSource()
            .addValue("entryId", target.entryId())
            .addValue("storageObjectId", storageObjectId));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        return "COMMITTING";
    }

    @Transactional
    public void markPinnedIfcScanPassed(FinalizationClaim expected, Long storageObjectId,
        StorageService.ObjectWriteResult scanned, Instant now) {
        markScanPassed(expected, storageObjectId, now, null);
        String pin = scanned.objectVersionId();
        if (pin == null || pin.isBlank()) {
            pin = "etag:" + scanned.etag().trim().replace("\"", "").toLowerCase(java.util.Locale.ROOT);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries entry
            JOIN data_storage_objects o ON o.id=entry.staging_storage_object_id
            SET entry.ifc_scan_binding_sha256 = %s
            WHERE entry.id=:entry AND entry.session_id=:session AND entry.state='COMMITTING'
              AND entry.ifc_scan_binding_sha256 IS NULL AND o.id=:object
              AND o.deleted=0 AND o.delete_token=0 AND o.provider='MINIO' AND o.source_provider='RESUMABLE_UPLOAD'
              AND o.storage_state='OBJECT_STORED' AND o.migration_status='STAGED' AND o.content_type='application/ifc'
              AND BINARY o.bucket=BINARY :bucket AND BINARY o.object_key=BINARY :key
              AND BINARY o.exact_source_pin=BINARY :pin AND o.size_bytes=:size
              AND LOWER(TRIM(o.checksum))=LOWER(:checksum)
            """.formatted(IFC_SCAN_BINDING), new MapSqlParameterSource("entry", expected.target().entryId())
            .addValue("session", expected.target().sessionId()).addValue("object", storageObjectId)
            .addValue("bucket", scanned.bucket()).addValue("key", scanned.objectKey())
            .addValue("pin", pin).addValue("size", scanned.sizeBytes()).addValue("checksum", scanned.checksum()));
        if (updated != 1) throw ifcSourceChanged();
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public java.util.Optional<OrdinaryIfcQualification> lockOrdinaryIfcQualification(CommitClaim claim) {
        var rows = jdbcTemplate.query("""
            SELECT entry.ifc_scan_binding_sha256, entry.ifc_conflict_file_row_version,
                   CASE WHEN o.deleted=0 AND o.delete_token=0 AND o.provider='MINIO'
                        AND o.source_provider='RESUMABLE_UPLOAD' AND o.storage_state='OBJECT_STORED'
                        AND o.migration_status='STAGED' AND o.content_type='application/ifc'
                        AND o.exact_source_pin IS NOT NULL AND o.size_bytes=entry.declared_size_bytes
                        AND LOWER(TRIM(o.checksum))=LOWER(entry.declared_checksum)
                        THEN %s END AS current_binding
            FROM data_file_upload_entries entry
            JOIN data_storage_objects o ON o.id=entry.staging_storage_object_id
            WHERE entry.id=:entry AND entry.session_id=:session AND entry.state='COMMITTING' AND o.id=:object
            FOR UPDATE
            """.formatted(IFC_SCAN_BINDING), new MapSqlParameterSource("entry", claim.target().entryId())
            .addValue("session", claim.target().sessionId()).addValue("object", claim.storageObjectId()), (rs, n) ->
                new IfcScanRow(rs.getString("ifc_scan_binding_sha256"), rs.getString("current_binding"),
                    rs.getObject("ifc_conflict_file_row_version", Long.class)));
        if (rows.size() != 1) throw ifcSourceChanged();
        var row = rows.getFirst();
        if (row.scannedBinding() == null) return java.util.Optional.empty();
        if (!row.scannedBinding().equals(row.currentBinding())) throw ifcSourceChanged();
        return java.util.Optional.of(new OrdinaryIfcQualification(row.conflictFileRowVersion()));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void completeOrdinaryIfcSource(CommitClaim claim) {
        int updated = jdbcTemplate.update("""
            UPDATE data_storage_objects o
            JOIN data_file_upload_entries entry ON entry.staging_storage_object_id=o.id
            SET o.migration_status='COMPLETED', o.updated_by=:actor
            WHERE entry.id=:entry AND entry.session_id=:session AND entry.state='COMMITTING'
              AND o.id=:object AND o.migration_status='STAGED' AND entry.ifc_scan_binding_sha256=%s
            """.formatted(IFC_SCAN_BINDING), new MapSqlParameterSource("entry", claim.target().entryId())
            .addValue("session", claim.target().sessionId()).addValue("object", claim.storageObjectId())
            .addValue("actor", claim.target().userId()));
        if (updated != 1) throw ifcSourceChanged();
    }

    private static BusinessException ifcSourceChanged() {
        return new BusinessException("UPLOAD_IFC_SOURCE_CHANGED", "已扫描的 IFC 固定来源发生变化", HttpStatus.CONFLICT);
    }

    public record OrdinaryIfcQualification(Long conflictFileRowVersion) {}

    private record IfcScanRow(String scannedBinding, String currentBinding, Long conflictFileRowVersion) {}

    @Transactional
    public CommitClaim claimForCommit(
        Long projectId,
        Long userId,
        String sessionId,
        Long entryId,
        Instant now
    ) {
        FinalizationTarget target = queryFinalizationTarget(projectId, userId, sessionId, entryId, true);
        if (!target.expiresAt().isAfter(now) || !"COMMITTING".equals(target.entryState())) {
            throw new BusinessException("UPLOAD_ENTRY_NOT_COMMITTABLE", "当前上传文件不能提交", HttpStatus.CONFLICT);
        }
        CommitEntryReference reference = commitEntryReference(entryId);
        List<StorageService.ObjectWriteResult> objects = jdbcTemplate.query("""
            SELECT provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                   source_uri_digest, last_verified_at
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND source_provider = 'RESUMABLE_UPLOAD'
              AND storage_state = 'OBJECT_STORED'
              AND deleted = 0
            LIMIT 1
            FOR UPDATE
            """, new MapSqlParameterSource("storageObjectId", reference.storageObjectId()), (rs, rowNum) ->
                new StorageService.ObjectWriteResult(
                    rs.getString("provider"), rs.getString("bucket"), rs.getString("object_key"),
                    rs.getString("etag"), rs.getString("checksum"), rs.getString("content_type"),
                    rs.getLong("size_bytes"), rs.getString("source_uri_digest"),
                    rs.getTimestamp("last_verified_at").toInstant()
                ));
        if (objects.size() != 1) {
            throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "待提交对象状态无效", HttpStatus.CONFLICT);
        }
        return new CommitClaim(target, reference.storageObjectId(), objects.getFirst(), reference.targetFileId());
    }

    @Transactional
    public CommitClaim claimForConflictDecision(
        Long projectId,
        Long userId,
        String sessionId,
        Long entryId,
        Instant now
    ) {
        FinalizationTarget target = queryFinalizationTarget(projectId, userId, sessionId, entryId, true);
        CommitEntryReference reference = commitEntryReference(entryId);
        if (!target.expiresAt().isAfter(now) || !"WAITING_FOR_CONFLICT".equals(target.entryState())
            || reference.targetFileId() == null) {
            throw new BusinessException("UPLOAD_CONFLICT_NOT_PENDING", "当前上传文件没有待处理的同名冲突", HttpStatus.CONFLICT);
        }
        List<StorageService.ObjectWriteResult> objects = jdbcTemplate.query("""
            SELECT provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                   source_uri_digest, last_verified_at
            FROM data_storage_objects
            WHERE id = :storageObjectId
              AND source_provider = 'RESUMABLE_UPLOAD'
              AND storage_state = 'OBJECT_STORED'
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("storageObjectId", reference.storageObjectId()), (rs, rowNum) ->
                new StorageService.ObjectWriteResult(
                    rs.getString("provider"), rs.getString("bucket"), rs.getString("object_key"),
                    rs.getString("etag"), rs.getString("checksum"), rs.getString("content_type"),
                    rs.getLong("size_bytes"), rs.getString("source_uri_digest"),
                    rs.getTimestamp("last_verified_at").toInstant()
                ));
        if (objects.size() != 1) {
            throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "待提交对象状态无效", HttpStatus.CONFLICT);
        }
        return new CommitClaim(target, reference.storageObjectId(), objects.getFirst(), reference.targetFileId());
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean completeTemporaryIfcSource(CommitClaim expected, Long fileId, Long revisionId,
        Long platformObjectVersionId, Instant now) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Temporary IFC completion requires the upload commit transaction");
        }
        if (expected == null || expected.target() == null || expected.object() == null
            || fileId == null || fileId <= 0 || revisionId == null || revisionId <= 0
            || platformObjectVersionId == null || platformObjectVersionId <= 0 || now == null) throw invalidTemporaryIfcSource();
        var target = expected.target();
        var object = expected.object();
        String checksum = temporarySha256(object.checksum());
        if (!"COMMITTING".equals(target.entryState())
            || !("PREPARED".equals(target.sessionStatus()) || "UPLOADING".equals(target.sessionStatus()))
            || target.expiresAt() == null || !target.expiresAt().isAfter(now)
            || target.projectId() == null || target.projectId() <= 0 || target.userId() == null || target.userId() <= 0
            || target.sessionId() == null || target.sessionId().isBlank() || target.entryId() == null || target.entryId() <= 0
            || target.targetDirectoryId() == null || target.targetDirectoryId() <= 0
            || expected.storageObjectId() == null || expected.storageObjectId() <= 0
            || !"ifc".equals(TemporaryModelUploadPolicy.extension(target.originalName()))
            || !"MINIO".equals(object.provider()) || !"application/ifc".equals(object.contentType())
            || object.bucket() == null || object.bucket().isBlank() || object.objectKey() == null
            || !object.objectKey().matches("objects/[0-9a-f]{2}/[0-9a-f]{32}")
            || object.etag() == null || object.etag().isBlank() || object.etag().length() > 200
            || object.etag().chars().anyMatch(Character::isISOControl)
            || object.verifiedAt() == null || object.sourceUriDigest() == null
            || object.sourceUriDigest().isBlank() || checksum == null
            || !checksum.equals(temporarySha256(target.declaredChecksum()))
            || object.sizeBytes() == null || object.sizeBytes() <= 0 || object.sizeBytes() != target.declaredSizeBytes()
            || (object.objectVersionId() != null && !object.objectVersionId().isBlank())) throw invalidTemporaryIfcSource();
        var parameters = new MapSqlParameterSource("projectId", target.projectId()).addValue("userId", target.userId())
            .addValue("sessionId", target.sessionId()).addValue("entryId", target.entryId())
            .addValue("targetDirectoryId", target.targetDirectoryId()).addValue("relativePath", target.requestedRelativePath())
            .addValue("originalName", target.originalName()).addValue("declaredContentType", target.declaredContentType())
            .addValue("declaredChecksum", target.declaredChecksum()).addValue("checksum", checksum)
            .addValue("sizeBytes", object.sizeBytes()).addValue("storageObjectId", expected.storageObjectId())
            .addValue("fileId", fileId).addValue("revisionId", revisionId).addValue("platformObjectVersionId", platformObjectVersionId)
            .addValue("sourceUploadId", target.sessionId() + ":" + target.entryId())
            .addValue("bucket", object.bucket()).addValue("objectKey", object.objectKey()).addValue("etag", object.etag())
            .addValue("sourceUriDigest", object.sourceUriDigest()).addValue("verifiedAt", Timestamp.from(object.verifiedAt()));
        // COMMITTING is the existing durable transition after verifier SAFE, not a separate scan receipt.
        List<String> states = jdbcTemplate.queryForList("""
            SELECT source.migration_status
            FROM data_file_upload_sessions session
            JOIN data_file_upload_entries entry ON entry.session_id=session.id
            JOIN core_projects project ON project.id=session.project_id
            JOIN core_users actor ON actor.id=session.user_id
            JOIN data_project_storage_workspaces workspace ON workspace.project_id=project.id
            JOIN data_nas_directory_records root ON root.id=workspace.root_directory_id AND root.project_id=project.id
            JOIN collab_project_spaces space ON space.project_id=project.id
            JOIN data_file_resources file ON file.id=:fileId AND file.project_id=project.id
            JOIN data_nas_directory_records parent ON parent.id=file.logical_directory_id AND parent.project_id=project.id
            JOIN data_file_revisions revision ON revision.id=:revisionId AND revision.project_id=project.id
              AND revision.file_id=file.id AND file.current_revision_id=revision.id
            JOIN data_file_revision_objects binding ON binding.project_id=project.id AND binding.file_id=file.id
              AND binding.revision_id=revision.id AND binding.object_version_id=:platformObjectVersionId
            JOIN data_file_object_versions version ON version.id=binding.object_version_id AND version.file_id=file.id
            JOIN data_storage_objects source ON source.id=version.storage_object_id AND source.id=entry.staging_storage_object_id
            WHERE project.id=:projectId AND project.asset_source='TEMPORARY'
              AND project.status='ACTIVE' AND project.asset_status='ACTIVE' AND project.deleted=0
              AND actor.id=:userId AND actor.status='ACTIVE' AND actor.account_type='COMPANY' AND actor.deleted=0
              AND workspace.deleted=0 AND workspace.storage_mode='OBJECT_PRIMARY' AND workspace.workspace_status='READY'
              AND root.deleted=0 AND root.status='ACTIVE' AND root.root_node=1 AND root.directory_mode='LOGICAL_OBJECT'
              AND parent.deleted=0 AND parent.status='ACTIVE' AND parent.directory_mode='LOGICAL_OBJECT'
              AND space.status='ACTIVE' AND session.id=:sessionId AND session.user_id=:userId
              AND session.status IN ('PREPARED','UPLOADING') AND session.expires_at>UTC_TIMESTAMP(6)
              AND entry.id=:entryId AND entry.target_directory_id=:targetDirectoryId
              AND BINARY entry.requested_relative_path <=> BINARY :relativePath
              AND BINARY entry.original_name=BINARY :originalName
              AND BINARY entry.declared_content_type <=> BINARY :declaredContentType
              AND BINARY entry.declared_checksum=BINARY :declaredChecksum AND entry.declared_size_bytes=:sizeBytes
              AND (entry.target_file_id IS NULL OR entry.target_file_id=:fileId)
              AND (entry.target_revision_id IS NULL OR entry.target_revision_id=:revisionId)
              AND (entry.target_object_version_id IS NULL OR entry.target_object_version_id=:platformObjectVersionId)
              AND (entry.state='COMMITTING' OR (entry.state='AVAILABLE' AND source.migration_status='COMPLETED'
                AND entry.target_file_id=:fileId AND entry.target_revision_id=:revisionId
                AND entry.target_object_version_id=:platformObjectVersionId))
              AND file.file_kind='MODEL' AND file.deleted=0 AND file.delete_token=0
              AND file.logical_quarantine_record_id IS NULL AND file.source_state='SOURCE_ACTIVE'
              AND UPPER(COALESCE(file.process_status,'ACTIVE')) NOT IN ('ARCHIVED','QUARANTINED','DELETED','DELETE_REQUESTED','PENDING_DELETE')
              AND BINARY file.original_name=BINARY :originalName AND file.mime_type='application/ifc'
              AND revision.status='READY' AND BINARY revision.source_upload_session_id=BINARY :sourceUploadId
              AND BINARY revision.original_name=BINARY :originalName AND revision.mime_type='application/ifc'
              AND binding.current_read=1 AND binding.retired_at IS NULL
              AND version.active=1 AND version.deleted=0 AND version.delete_token=0
              AND version.storage_state='OBJECT_STORED' AND version.migration_status='COMPLETED'
              AND source.id=:storageObjectId AND source.provider='MINIO' AND source.source_provider='RESUMABLE_UPLOAD'
              AND source.storage_state='OBJECT_STORED' AND source.migration_status IN ('STAGED','COMPLETED')
              AND source.deleted=0 AND source.delete_token=0 AND source.content_type='application/ifc'
              AND BINARY source.bucket=BINARY :bucket AND BINARY source.object_key=BINARY :objectKey
              AND BINARY source.etag=BINARY :etag AND BINARY source.source_uri_digest=BINARY :sourceUriDigest
              AND source.last_verified_at=:verifiedAt AND (source.object_version IS NULL OR source.object_version='')
              AND source.exact_source_pin=CONCAT('etag:',LOWER(REPLACE(TRIM(:etag),'"','')))
              AND LOWER(TRIM(source.checksum))=:checksum AND LOWER(TRIM(revision.checksum))=:checksum
              AND LOWER(TRIM(version.checksum))=:checksum AND source.size_bytes=:sizeBytes
              AND revision.size_bytes=:sizeBytes AND version.size_bytes=:sizeBytes AND version.content_type='application/ifc'
              AND NOT EXISTS (SELECT 1 FROM data_file_object_versions other_version
                WHERE other_version.storage_object_id=source.id AND other_version.id<>version.id AND other_version.deleted=0)
              AND NOT EXISTS (SELECT 1 FROM data_file_upload_entries other_entry
                WHERE other_entry.staging_storage_object_id=source.id AND other_entry.id<>entry.id)
              AND NOT EXISTS (SELECT 1 FROM data_file_upload_cleanup_tasks cleanup WHERE cleanup.storage_object_id=source.id)
            FOR UPDATE
            """, parameters, String.class);
        if (states.size() != 1) throw invalidTemporaryIfcSource();
        if ("COMPLETED".equals(states.getFirst())) return false;
        if (!"STAGED".equals(states.getFirst())) throw invalidTemporaryIfcSource();
        int updated = jdbcTemplate.update("""
            UPDATE data_storage_objects SET migration_status='COMPLETED', updated_by=:userId
            WHERE id=:storageObjectId AND migration_status='STAGED' AND deleted=0 AND delete_token=0
              AND provider='MINIO' AND source_provider='RESUMABLE_UPLOAD' AND storage_state='OBJECT_STORED'
              AND BINARY bucket=BINARY :bucket AND BINARY object_key=BINARY :objectKey AND BINARY etag=BINARY :etag
              AND BINARY source_uri_digest=BINARY :sourceUriDigest AND last_verified_at=:verifiedAt
              AND LOWER(TRIM(checksum))=:checksum AND size_bytes=:sizeBytes AND content_type='application/ifc'
            """, parameters);
        if (updated != 1) throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传源对象在提交期间发生变化", HttpStatus.CONFLICT);
        return true;
    }

    private static BusinessException invalidTemporaryIfcSource() {
        return new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "临时IFC源文件提交状态不一致，请重新上传", HttpStatus.CONFLICT);
    }

    private static String temporarySha256(String value) {
        if (value == null) return null;
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT).replaceFirst("^sha256:", "");
        return normalized.matches("[0-9a-f]{64}") ? normalized : null;
    }

    @Transactional
    public String markAvailable(
        CommitClaim expected,
        Long fileId,
        Long revisionId,
        Long objectVersionId,
        Long eventId,
        Instant now
    ) {
        if (fileId == null || revisionId == null || objectVersionId == null || eventId == null) {
            throw new BusinessException("UPLOAD_COMMIT_RESULT_INVALID", "上传提交结果无效", HttpStatus.CONFLICT);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET target_file_id = :fileId,
                target_revision_id = :revisionId,
                target_object_version_id = :objectVersionId,
                state = 'AVAILABLE',
                completed_at = :completedAt,
                row_version = row_version + 1
            WHERE id = :entryId
              AND session_id = :sessionId
              AND staging_storage_object_id = :storageObjectId
              AND state = 'COMMITTING'
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId)
            .addValue("objectVersionId", objectVersionId)
            .addValue("completedAt", Timestamp.from(now))
            .addValue("entryId", expected.target().entryId())
            .addValue("sessionId", expected.target().sessionId())
            .addValue("storageObjectId", expected.storageObjectId()));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        jdbcTemplate.update("""
            UPDATE data_storage_objects
            SET migration_status = 'COMPLETED', updated_by = :userId
            WHERE id = :storageObjectId
              AND source_provider = 'RESUMABLE_UPLOAD'
              AND storage_state = 'OBJECT_STORED'
              AND migration_status = 'STAGED'
              AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("storageObjectId", expected.storageObjectId())
            .addValue("userId", expected.target().userId()));
        return "AVAILABLE";
    }

    @Transactional
    public String markWaitingForConflict(CommitClaim expected, Long existingFileId, Instant now) {
        return markWaitingForConflict(expected, existingFileId, null, now);
    }

    @Transactional
    public String markWaitingForConflict(CommitClaim expected, Long existingFileId, Long ifcFileRowVersion, Instant now) {
        if (existingFileId == null || existingFileId <= 0) {
            throw new BusinessException("UPLOAD_CONFLICT_TARGET_INVALID", "同名文件状态无效", HttpStatus.CONFLICT);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET target_file_id = :existingFileId,
                ifc_conflict_file_row_version = :ifcFileRowVersion,
                state = 'WAITING_FOR_CONFLICT',
                row_version = row_version + 1
            WHERE id = :entryId
              AND session_id = :sessionId
              AND staging_storage_object_id = :storageObjectId
              AND state = 'COMMITTING'
            """, new MapSqlParameterSource()
            .addValue("existingFileId", existingFileId)
            .addValue("ifcFileRowVersion", ifcFileRowVersion)
            .addValue("entryId", expected.target().entryId())
            .addValue("sessionId", expected.target().sessionId())
            .addValue("storageObjectId", expected.storageObjectId()));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        return "WAITING_FOR_CONFLICT";
    }

    @Transactional
    public String applyConflictDecision(CommitClaim expected, String action, Instant now) {
        if (!"SKIP".equals(action) && !"OVERWRITE".equals(action)) {
            throw new BusinessException("UPLOAD_CONFLICT_ACTION_INVALID", "同名文件处理方式无效", HttpStatus.BAD_REQUEST);
        }
        if (expected.conflictFileId() == null || expected.conflictFileId() <= 0) {
            throw new BusinessException("UPLOAD_CONFLICT_TARGET_INVALID", "同名文件状态无效", HttpStatus.CONFLICT);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET conflict_action = :action,
                state = CASE WHEN :action = 'SKIP' THEN 'SKIPPED' ELSE 'COMMITTING' END,
                completed_at = CASE WHEN :action = 'SKIP' THEN :completedAt ELSE NULL END,
                row_version = row_version + 1
            WHERE id = :entryId
              AND session_id = :sessionId
              AND target_file_id = :targetFileId
              AND staging_storage_object_id = :storageObjectId
              AND state = 'WAITING_FOR_CONFLICT'
            """, new MapSqlParameterSource()
            .addValue("action", action)
            .addValue("completedAt", Timestamp.from(now))
            .addValue("entryId", expected.target().entryId())
            .addValue("sessionId", expected.target().sessionId())
            .addValue("targetFileId", expected.conflictFileId())
            .addValue("storageObjectId", expected.storageObjectId()));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        if ("SKIP".equals(action)) {
            scheduleCleanup(expected.target().sessionId(), expected.target().entryId(), expected.storageObjectId());
            return "SKIPPED";
        }
        return "COMMITTING";
    }

    @Transactional
    public void markScanRejected(
        FinalizationClaim expected,
        Long storageObjectId,
        String failureCode,
        String failureMessage,
        Instant now
    ) {
        FinalizationTarget target = queryFinalizationTarget(
            expected.target().projectId(), expected.target().userId(), expected.target().sessionId(),
            expected.target().entryId(), true
        );
        if (!sameFinalizationScope(expected.target(), target) || !"SCANNING".equals(target.entryState())) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET state = 'FAILED', failure_code = :failureCode, failure_message = :failureMessage,
                completed_at = :completedAt, row_version = row_version + 1
            WHERE id = :entryId
              AND staging_storage_object_id = :storageObjectId
              AND state = 'SCANNING'
            """, new MapSqlParameterSource()
            .addValue("entryId", target.entryId())
            .addValue("storageObjectId", storageObjectId)
            .addValue("failureCode", safeFailureCode(failureCode))
            .addValue("failureMessage", safeFailureMessage(failureMessage))
            .addValue("completedAt", Timestamp.from(now)));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        scheduleCleanup(target.sessionId(), target.entryId(), storageObjectId);
    }

    public void markRetrying(FinalizationClaim expected) {
        jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET state = 'RETRYING', row_version = row_version + 1
            WHERE id = :entryId
              AND session_id = :sessionId
              AND state = 'VERIFYING'
              AND staging_storage_object_id IS NULL
            """, new MapSqlParameterSource()
            .addValue("entryId", expected.target().entryId())
            .addValue("sessionId", expected.target().sessionId()));
    }

    @Transactional
    public PartReceipt recordPart(
        PartTarget expected,
        int partNumber,
        StorageService.ObjectWriteResult object
    ) {
        PartTarget target = queryPartTarget(
            expected.projectId(), expected.userId(), expected.sessionId(), expected.entryId(), true
        );
        if (!sameTarget(expected, target)) {
            throw new BusinessException("UPLOAD_ENTRY_CHANGED", "上传文件状态已变化", HttpStatus.CONFLICT);
        }
        requireWritableTarget(target);
        if (partNumber <= 0 || partNumber > target.partCount()) {
            throw new BusinessException("UPLOAD_PART_INVALID", "上传分片编号无效", HttpStatus.BAD_REQUEST);
        }
        PartReceipt existing = findPart(target.entryId(), partNumber, object.checksum(), object.sizeBytes());
        if (existing != null) {
            return existing;
        }
        Long storageObjectId = insertStorageObject(object, target.userId());
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_upload_parts (
                entry_id, part_number, size_bytes, checksum, storage_object_id, status, received_at
            ) VALUES (
                :entryId, :partNumber, :sizeBytes, :checksum, :storageObjectId, 'STORED', CURRENT_TIMESTAMP
            )
            """, new MapSqlParameterSource()
            .addValue("entryId", target.entryId())
            .addValue("partNumber", partNumber)
            .addValue("sizeBytes", object.sizeBytes())
            .addValue("checksum", object.checksum())
            .addValue("storageObjectId", storageObjectId), keyHolder);
        jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET state = 'UPLOADING', row_version = row_version + 1
            WHERE id = :entryId
            """, new MapSqlParameterSource("entryId", target.entryId()));
        jdbcTemplate.update("""
            UPDATE data_file_upload_sessions
            SET status = 'UPLOADING', row_version = row_version + 1
            WHERE id = :sessionId AND status = 'PREPARED'
            """, new MapSqlParameterSource("sessionId", target.sessionId()));
        return new PartReceipt(Objects.requireNonNull(keyHolder.getKey()).longValue(), storageObjectId,
            object.checksum(), object.sizeBytes(), false);
    }

    private PartTarget queryPartTarget(
        Long projectId,
        Long userId,
        String sessionId,
        Long entryId,
        boolean forUpdate
    ) {
        List<PartTarget> targets = jdbcTemplate.query("""
            SELECT session.id AS session_id, session.project_id, session.user_id,
                   session.status AS session_status, session.expires_at,
                   entry.id AS entry_id, entry.state AS entry_state, entry.declared_size_bytes,
                   entry.chunk_size_bytes, entry.part_count
            FROM data_file_upload_sessions session
            JOIN data_file_upload_entries entry ON entry.session_id = session.id
            WHERE session.id = :sessionId
              AND session.project_id = :projectId
              AND session.user_id = :userId
              AND entry.id = :entryId
            LIMIT 1
            """ + (forUpdate ? " FOR UPDATE" : ""), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("sessionId", sessionId)
            .addValue("entryId", entryId), (rs, rowNum) -> new PartTarget(
                rs.getString("session_id"), rs.getLong("project_id"), rs.getLong("user_id"),
                rs.getLong("entry_id"), rs.getString("session_status"), rs.getString("entry_state"),
                rs.getLong("declared_size_bytes"), rs.getLong("chunk_size_bytes"),
                rs.getInt("part_count"), rs.getTimestamp("expires_at").toInstant()
            ));
        return targets.stream().findFirst().orElseThrow(() -> new BusinessException(
            "UPLOAD_ENTRY_NOT_FOUND", "上传文件不存在或不属于当前项目", HttpStatus.NOT_FOUND
        ));
    }

    private FinalizationTarget queryFinalizationTarget(
        Long projectId,
        Long userId,
        String sessionId,
        Long entryId,
        boolean forUpdate
    ) {
        List<FinalizationTarget> targets = jdbcTemplate.query("""
            SELECT session.id AS session_id, session.project_id, session.user_id,
                   session.status AS session_status, session.expires_at,
                   entry.id AS entry_id, entry.target_directory_id, entry.requested_relative_path,
                   entry.original_name, entry.declared_content_type, entry.declared_size_bytes,
                   entry.declared_checksum, entry.conflict_action, entry.upload_intent,
                   entry.expected_target_file_row_version, entry.state AS entry_state,
                   entry.part_count, entry.chunk_size_bytes
            FROM data_file_upload_sessions session
            JOIN data_file_upload_entries entry ON entry.session_id = session.id
            WHERE session.id = :sessionId
              AND session.project_id = :projectId
              AND session.user_id = :userId
              AND entry.id = :entryId
            LIMIT 1
            """ + (forUpdate ? " FOR UPDATE" : ""), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("sessionId", sessionId)
            .addValue("entryId", entryId), (rs, rowNum) -> new FinalizationTarget(
                rs.getString("session_id"), rs.getLong("project_id"), rs.getLong("user_id"),
                rs.getLong("entry_id"), rs.getLong("target_directory_id"),
                rs.getString("requested_relative_path"), rs.getString("original_name"),
                rs.getString("declared_content_type"), rs.getLong("declared_size_bytes"),
                rs.getString("declared_checksum"), rs.getString("conflict_action"),
                rs.getString("upload_intent"),
                rs.getObject("expected_target_file_row_version", Long.class),
                rs.getString("session_status"),
                rs.getString("entry_state"), rs.getInt("part_count"), rs.getLong("chunk_size_bytes"),
                rs.getTimestamp("expires_at").toInstant()
            ));
        return targets.stream().findFirst().orElseThrow(() -> new BusinessException(
            "UPLOAD_ENTRY_NOT_FOUND", "上传文件不存在或不属于当前项目", HttpStatus.NOT_FOUND
        ));
    }

    private List<StorageService.ResumableUploadPartReference> listStoredParts(Long entryId) {
        return jdbcTemplate.query("""
            SELECT part.part_number, object.provider, object.bucket, object.object_key,
                   part.checksum, part.size_bytes
            FROM data_file_upload_parts part
            JOIN data_storage_objects object ON object.id = part.storage_object_id
            WHERE part.entry_id = :entryId
              AND part.status = 'STORED'
              AND object.deleted = 0
              AND object.storage_state = 'OBJECT_STORED'
            ORDER BY part.part_number ASC
            """, new MapSqlParameterSource("entryId", entryId), (rs, rowNum) ->
                new StorageService.ResumableUploadPartReference(
                    rs.getInt("part_number"), rs.getString("provider"), rs.getString("bucket"),
                    rs.getString("object_key"), rs.getString("checksum"), rs.getLong("size_bytes")
                ));
    }

    private boolean sameVersionTarget(
        Long projectId,
        Long userId,
        String sessionId,
        int entryOrdinal,
        Long targetFileId,
        long expectedFileRowVersion
    ) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_file_upload_sessions session
            JOIN data_file_upload_entries entry ON entry.session_id = session.id
            JOIN data_file_resources file
              ON file.id = entry.target_file_id
             AND file.project_id = session.project_id
            WHERE session.id = :sessionId
              AND session.project_id = :projectId
              AND session.user_id = :userId
              AND entry.entry_ordinal = :entryOrdinal
              AND entry.target_file_id = :targetFileId
              AND entry.upload_intent = 'CREATE_REVISION'
              AND entry.conflict_action = 'OVERWRITE'
              AND entry.expected_target_file_row_version = :expectedFileRowVersion
              AND file.row_version = :expectedFileRowVersion
              AND file.deleted = 0
              AND UPPER(file.file_kind) <> 'MODEL'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("sessionId", sessionId)
            .addValue("entryOrdinal", entryOrdinal)
            .addValue("targetFileId", targetFileId)
            .addValue("expectedFileRowVersion", expectedFileRowVersion), Integer.class);
        return count != null && count == 1;
    }

    private CommitEntryReference commitEntryReference(Long entryId) {
        List<CommitEntryReference> entries = jdbcTemplate.query("""
            SELECT staging_storage_object_id, target_file_id
            FROM data_file_upload_entries
            WHERE id = :entryId
              AND staging_storage_object_id IS NOT NULL
            LIMIT 1
            """, new MapSqlParameterSource("entryId", entryId), (rs, rowNum) -> new CommitEntryReference(
                rs.getLong("staging_storage_object_id"), rs.getObject("target_file_id", Long.class)
            ));
        if (entries.size() != 1) {
            throw new BusinessException("UPLOAD_FINAL_OBJECT_INVALID", "待提交对象状态无效", HttpStatus.CONFLICT);
        }
        return entries.getFirst();
    }

    private void scheduleCleanup(String sessionId, Long entryId, Long storageObjectId) {
        jdbcTemplate.update("""
            INSERT INTO data_file_upload_cleanup_tasks (
                session_id, entry_id, storage_object_id, status, next_attempt_at
            ) VALUES (
                :sessionId, :entryId, :storageObjectId, 'PENDING', CURRENT_TIMESTAMP
            )
            ON DUPLICATE KEY UPDATE
                status = CASE WHEN status = 'CLEANED' THEN status ELSE 'PENDING' END,
                next_attempt_at = CASE WHEN status = 'CLEANED' THEN next_attempt_at ELSE CURRENT_TIMESTAMP END
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("entryId", entryId)
            .addValue("storageObjectId", storageObjectId));
    }

    private void scheduleConsumedPartCleanup(String sessionId, Long entryId) {
        List<Long> storageObjectIds = jdbcTemplate.queryForList("""
            SELECT part.storage_object_id
            FROM data_file_upload_parts part
            LEFT JOIN data_file_object_versions version
              ON version.storage_object_id = part.storage_object_id
             AND version.deleted = 0
            WHERE part.entry_id = :entryId
              AND part.status = 'STORED'
              AND version.id IS NULL
            ORDER BY part.part_number ASC
            """, new MapSqlParameterSource("entryId", entryId), Long.class);
        for (Long storageObjectId : storageObjectIds) {
            scheduleCleanup(sessionId, entryId, storageObjectId);
        }
    }

    private String pause(StoredSession session, Instant now) {
        requireUnexpired(session, now);
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_sessions
            SET status = 'PAUSED', paused_at = :pausedAt, row_version = row_version + 1
            WHERE id = :sessionId
              AND status IN ('PREPARED', 'UPLOADING')
            """, new MapSqlParameterSource()
            .addValue("sessionId", session.id())
            .addValue("pausedAt", Timestamp.from(now)));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_SESSION_STATE_CONFLICT", "当前上传会话不能暂停", HttpStatus.CONFLICT);
        }
        return "PAUSED";
    }

    private String resume(StoredSession session, Instant now) {
        requireUnexpired(session, now);
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_sessions
            SET status = 'UPLOADING', row_version = row_version + 1
            WHERE id = :sessionId
              AND status = 'PAUSED'
            """, new MapSqlParameterSource("sessionId", session.id()));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_SESSION_STATE_CONFLICT", "当前上传会话不能继续", HttpStatus.CONFLICT);
        }
        return "UPLOADING";
    }

    private String cancel(StoredSession session, Instant now) {
        if (!("PREPARED".equals(session.status()) || "UPLOADING".equals(session.status())
            || "PAUSED".equals(session.status()))) {
            throw new BusinessException("UPLOAD_SESSION_STATE_CONFLICT", "当前上传会话不能取消", HttpStatus.CONFLICT);
        }
        List<SessionEntryState> entries = jdbcTemplate.query("""
            SELECT id, state
            FROM data_file_upload_entries
            WHERE session_id = :sessionId
            ORDER BY id ASC
            FOR UPDATE
            """, new MapSqlParameterSource("sessionId", session.id()), (rs, rowNum) ->
                new SessionEntryState(rs.getLong("id"), rs.getString("state")));
        jdbcTemplate.update("""
            UPDATE data_file_upload_entries
            SET state = 'CANCELLED', completed_at = :cancelledAt, row_version = row_version + 1
            WHERE session_id = :sessionId
              AND state IN ('PREPARED', 'UPLOADING', 'RETRYING', 'WAITING_FOR_CONFLICT',
                            'VERIFYING', 'SCANNING', 'COMMITTING')
            """, new MapSqlParameterSource()
            .addValue("sessionId", session.id())
            .addValue("cancelledAt", Timestamp.from(now)));
        for (SessionEntryState entry : entries) {
            scheduleCancelledEntryCleanup(session.id(), entry.entryId());
        }
        int updated = jdbcTemplate.update("""
            UPDATE data_file_upload_sessions
            SET status = 'CANCELLED', cancelled_at = :cancelledAt, row_version = row_version + 1
            WHERE id = :sessionId
              AND status IN ('PREPARED', 'UPLOADING', 'PAUSED')
            """, new MapSqlParameterSource()
            .addValue("sessionId", session.id())
            .addValue("cancelledAt", Timestamp.from(now)));
        if (updated != 1) {
            throw new BusinessException("UPLOAD_SESSION_STATE_CONFLICT", "当前上传会话不能取消", HttpStatus.CONFLICT);
        }
        return "CANCELLED";
    }

    private void scheduleCancelledEntryCleanup(String sessionId, Long entryId) {
        List<Long> storageObjectIds = jdbcTemplate.queryForList("""
            SELECT candidate.storage_object_id
            FROM (
                SELECT entry.staging_storage_object_id AS storage_object_id
                FROM data_file_upload_entries entry
                WHERE entry.id = :entryId
                  AND entry.staging_storage_object_id IS NOT NULL
                UNION
                SELECT part.storage_object_id
                FROM data_file_upload_parts part
                WHERE part.entry_id = :entryId
                  AND part.status = 'STORED'
            ) candidate
            LEFT JOIN data_file_object_versions version
              ON version.storage_object_id = candidate.storage_object_id
             AND version.deleted = 0
            WHERE version.id IS NULL
            """, new MapSqlParameterSource("entryId", entryId), Long.class);
        for (Long storageObjectId : storageObjectIds) {
            scheduleCleanup(sessionId, entryId, storageObjectId);
        }
    }

    private static void requireUnexpired(StoredSession session, Instant now) {
        if (!session.expiresAt().isAfter(now)) {
            throw new BusinessException("UPLOAD_SESSION_EXPIRED", "上传会话已过期", HttpStatus.GONE);
        }
    }

    private static void requireCompleteParts(
        FinalizationTarget target,
        List<StorageService.ResumableUploadPartReference> parts
    ) {
        if (parts.size() != target.partCount()) {
            throw new BusinessException("UPLOAD_PARTS_INCOMPLETE", "上传分片尚未接收完整", HttpStatus.CONFLICT);
        }
        long total = 0L;
        for (int index = 0; index < parts.size(); index++) {
            StorageService.ResumableUploadPartReference part = parts.get(index);
            if (part.partNumber() != index + 1 || part.sizeBytes() <= 0) {
                throw new BusinessException("UPLOAD_PARTS_INVALID", "上传分片状态无效", HttpStatus.CONFLICT);
            }
            total = Math.addExact(total, part.sizeBytes());
        }
        if (total != target.declaredSizeBytes()) {
            throw new BusinessException("UPLOAD_FINAL_SIZE_MISMATCH", "上传分片总大小不匹配", HttpStatus.CONFLICT);
        }
    }

    private static boolean sameFinalizationScope(FinalizationTarget expected, FinalizationTarget current) {
        return Objects.equals(expected.sessionId(), current.sessionId())
            && Objects.equals(expected.projectId(), current.projectId())
            && Objects.equals(expected.userId(), current.userId())
            && Objects.equals(expected.entryId(), current.entryId())
            && Objects.equals(expected.targetDirectoryId(), current.targetDirectoryId())
            && Objects.equals(expected.requestedRelativePath(), current.requestedRelativePath())
            && Objects.equals(expected.originalName(), current.originalName())
            && Objects.equals(expected.declaredContentType(), current.declaredContentType())
            && expected.declaredSizeBytes() == current.declaredSizeBytes()
            && Objects.equals(expected.declaredChecksum(), current.declaredChecksum())
            && Objects.equals(expected.conflictAction(), current.conflictAction())
            && Objects.equals(expected.uploadIntent(), current.uploadIntent())
            && Objects.equals(
                expected.expectedTargetFileRowVersion(),
                current.expectedTargetFileRowVersion()
            )
            && expected.partCount() == current.partCount()
            && expected.chunkSizeBytes() == current.chunkSizeBytes();
    }

    private static String safeFailureCode(String value) {
        return value == null || value.isBlank() ? "UPLOAD_SCAN_REJECTED" : value.trim().substring(0, Math.min(64, value.trim().length()));
    }

    private static String safeFailureMessage(String value) {
        return value == null || value.isBlank() ? "文件未通过安全检查" : value.trim().substring(0, Math.min(1000, value.trim().length()));
    }

    private PartReceipt findPart(Long entryId, int partNumber, String checksum, long sizeBytes) {
        List<PartReceipt> receipts = jdbcTemplate.query("""
            SELECT id, storage_object_id, checksum, size_bytes
            FROM data_file_upload_parts
            WHERE entry_id = :entryId
              AND part_number = :partNumber
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("entryId", entryId)
            .addValue("partNumber", partNumber), (rs, rowNum) -> new PartReceipt(
                rs.getLong("id"), rs.getLong("storage_object_id"), rs.getString("checksum"),
                rs.getLong("size_bytes"), true
            ));
        if (receipts.isEmpty()) {
            return null;
        }
        PartReceipt existing = receipts.getFirst();
        if (!existing.checksum().equalsIgnoreCase(checksum) || existing.sizeBytes() != sizeBytes) {
            throw new BusinessException("UPLOAD_PART_CONFLICT",
                "同一分片编号已使用不同内容上传", HttpStatus.CONFLICT);
        }
        return existing;
    }

    private Long insertStorageObject(StorageService.ObjectWriteResult object, Long userId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, etag, checksum, content_type, size_bytes,
                source_provider, source_uri_digest, storage_state, migration_status,
                last_verified_at, created_by, updated_by
            ) VALUES (
                :provider, :bucket, :objectKey, :etag, :checksum, :contentType, :sizeBytes,
                'RESUMABLE_UPLOAD', :sourceUriDigest, 'OBJECT_STORED', 'STAGED',
                :verifiedAt, :userId, :userId
            )
            """, new MapSqlParameterSource()
            .addValue("provider", object.provider())
            .addValue("bucket", object.bucket())
            .addValue("objectKey", object.objectKey())
            .addValue("etag", object.etag())
            .addValue("checksum", object.checksum())
            .addValue("contentType", object.contentType())
            .addValue("sizeBytes", object.sizeBytes())
            .addValue("sourceUriDigest", object.sourceUriDigest())
            .addValue("verifiedAt", Timestamp.from(object.verifiedAt()))
            .addValue("userId", userId), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    private static boolean sameTarget(PartTarget expected, PartTarget current) {
        // Progress may advance while bytes stream; the locked live state is checked separately.
        return Objects.equals(expected.sessionId(), current.sessionId())
            && Objects.equals(expected.projectId(), current.projectId())
            && Objects.equals(expected.userId(), current.userId())
            && Objects.equals(expected.entryId(), current.entryId())
            && expected.declaredSizeBytes() == current.declaredSizeBytes()
            && expected.chunkSizeBytes() == current.chunkSizeBytes()
            && expected.partCount() == current.partCount();
    }

    private static void requireWritableTarget(PartTarget target) {
        if (!target.expiresAt().isAfter(Instant.now())) {
            throw new BusinessException("UPLOAD_SESSION_EXPIRED", "上传会话已过期", HttpStatus.GONE);
        }
        if (!("PREPARED".equals(target.sessionStatus()) || "UPLOADING".equals(target.sessionStatus()))
            || !("PREPARED".equals(target.entryState()) || "UPLOADING".equals(target.entryState())
                || "RETRYING".equals(target.entryState()))) {
            throw new BusinessException("UPLOAD_ENTRY_NOT_WRITABLE", "当前上传文件不能继续接收分片", HttpStatus.CONFLICT);
        }
    }

    private void insertSession(CreateSession command) {
        jdbcTemplate.update("""
            INSERT INTO data_file_upload_sessions (
                id, project_id, user_id, idempotency_key, request_digest, status,
                expected_entry_count, declared_total_size_bytes, expires_at
            ) VALUES (
                :id, :projectId, :userId, :idempotencyKey, :requestDigest, 'PREPARED',
                :entryCount, :totalSizeBytes, :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("id", command.id())
            .addValue("projectId", command.projectId())
            .addValue("userId", command.userId())
            .addValue("idempotencyKey", command.idempotencyKey())
            .addValue("requestDigest", command.requestDigest())
            .addValue("entryCount", command.entries().size())
            .addValue("totalSizeBytes", command.totalSizeBytes())
            .addValue("expiresAt", Timestamp.from(command.expiresAt())));
    }

    private PreparedEntry insertEntry(String sessionId, int ordinal, CreateEntry entry) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_upload_entries (
                session_id, entry_ordinal, target_directory_id, requested_relative_path,
                original_name, declared_content_type, declared_size_bytes, declared_checksum,
                chunk_size_bytes, part_count, state
            ) VALUES (
                :sessionId, :entryOrdinal, :targetDirectoryId, :requestedRelativePath,
                :originalName, :contentType, :sizeBytes, :checksum,
                :chunkSizeBytes, :partCount, 'PREPARED'
            )
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("entryOrdinal", ordinal)
            .addValue("targetDirectoryId", entry.targetDirectoryId())
            .addValue("requestedRelativePath", entry.requestedRelativePath())
            .addValue("originalName", entry.originalName())
            .addValue("contentType", entry.contentType())
            .addValue("sizeBytes", entry.sizeBytes())
            .addValue("checksum", entry.checksum())
            .addValue("chunkSizeBytes", entry.plan().chunkSizeBytes())
            .addValue("partCount", entry.plan().partCount()), keyHolder);
        return new PreparedEntry(
            Objects.requireNonNull(keyHolder.getKey()).longValue(), ordinal, entry.targetDirectoryId(),
            entry.requestedRelativePath(), entry.originalName(), entry.contentType(), entry.sizeBytes(),
            entry.checksum(), entry.plan().chunkSizeBytes(), entry.plan().partCount(), "PREPARED"
        );
    }

    private StoredSession findByIdempotency(Long projectId, Long userId, String idempotencyKey, boolean forUpdate) {
        List<StoredSession> sessions = jdbcTemplate.query("""
            SELECT id, project_id, user_id, request_digest, status, expires_at
            FROM data_file_upload_sessions
            WHERE project_id = :projectId
              AND user_id = :userId
              AND idempotency_key = :idempotencyKey
            LIMIT 1
            """ + (forUpdate ? " FOR UPDATE" : ""), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("idempotencyKey", idempotencyKey), (rs, rowNum) -> new StoredSession(
                rs.getString("id"), rs.getLong("project_id"), rs.getLong("user_id"),
                rs.getString("request_digest"), rs.getString("status"), rs.getTimestamp("expires_at").toInstant()
            ));
        return sessions.stream().findFirst().orElse(null);
    }

    private StoredSession findById(Long projectId, Long userId, String sessionId, boolean forUpdate) {
        List<StoredSession> sessions = jdbcTemplate.query("""
            SELECT id, project_id, user_id, request_digest, status, expires_at
            FROM data_file_upload_sessions
            WHERE id = :sessionId
              AND project_id = :projectId
              AND user_id = :userId
            LIMIT 1
            """ + (forUpdate ? " FOR UPDATE" : ""), new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("projectId", projectId)
            .addValue("userId", userId), (rs, rowNum) -> new StoredSession(
                rs.getString("id"), rs.getLong("project_id"), rs.getLong("user_id"),
                rs.getString("request_digest"), rs.getString("status"), rs.getTimestamp("expires_at").toInstant()
            ));
        return sessions.stream().findFirst().orElseThrow(() -> new BusinessException(
            "UPLOAD_SESSION_NOT_FOUND", "上传会话不存在或不属于当前项目", HttpStatus.NOT_FOUND
        ));
    }

    private PreparedSession requireSameRequest(StoredSession existing, CreateSession command) {
        if (!existing.requestDigest().equalsIgnoreCase(command.requestDigest())) {
            throw new BusinessException("UPLOAD_IDEMPOTENCY_CONFLICT",
                "同一上传请求标识已用于不同文件批次", HttpStatus.CONFLICT);
        }
        return new PreparedSession(existing.id(), existing.projectId(), existing.userId(), existing.status(),
            existing.expiresAt(), findEntries(existing.id()));
    }

    private List<PreparedEntry> findEntries(String sessionId) {
        return jdbcTemplate.query("""
            SELECT id, entry_ordinal, target_directory_id, requested_relative_path,
                   original_name, declared_content_type, declared_size_bytes, declared_checksum,
                   chunk_size_bytes, part_count, state
            FROM data_file_upload_entries
            WHERE session_id = :sessionId
            ORDER BY entry_ordinal ASC
            """, new MapSqlParameterSource("sessionId", sessionId), (rs, rowNum) -> new PreparedEntry(
                rs.getLong("id"), rs.getInt("entry_ordinal"), rs.getLong("target_directory_id"),
                rs.getString("requested_relative_path"), rs.getString("original_name"),
                rs.getString("declared_content_type"), rs.getLong("declared_size_bytes"),
                rs.getString("declared_checksum"), rs.getLong("chunk_size_bytes"),
                rs.getInt("part_count"), rs.getString("state")
            ));
    }

    public record CreateSession(
        String id,
        Long projectId,
        Long userId,
        String idempotencyKey,
        String requestDigest,
        int expectedEntryCount,
        long totalSizeBytes,
        Instant expiresAt,
        List<CreateEntry> entries
    ) {
    }

    public record CreateEntry(
        Long targetDirectoryId,
        String requestedRelativePath,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum,
        ResumableUploadPolicy.UploadPlan plan
    ) {
    }

    public record PreparedSession(
        String id,
        Long projectId,
        Long userId,
        String status,
        Instant expiresAt,
        List<PreparedEntry> entries
    ) {
    }

    public record PreparedEntry(
        Long entryId,
        int entryOrdinal,
        Long targetDirectoryId,
        String requestedRelativePath,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum,
        long chunkSizeBytes,
        int partCount,
        String state
    ) {
    }

    public record SessionSnapshot(
        String sessionId,
        Long projectId,
        String state,
        Instant expiresAt,
        List<SessionEntrySnapshot> entries
    ) {
    }

    public record SessionEntrySnapshot(
        PreparedEntry entry, List<Integer> receivedPartNumbers, List<ReceivedPartSnapshot> receivedParts
    ) {
        public SessionEntrySnapshot(PreparedEntry entry, List<Integer> receivedPartNumbers) {
            this(entry, receivedPartNumbers, List.of());
        }
    }

    public record ReceivedPartSnapshot(int partNumber, long sizeBytes, String checksum) {
    }

    public record PartTarget(
        String sessionId,
        Long projectId,
        Long userId,
        Long entryId,
        String sessionStatus,
        String entryState,
        long declaredSizeBytes,
        long chunkSizeBytes,
        int partCount,
        Instant expiresAt
    ) {
    }

    public record PartReceipt(
        Long partId,
        Long storageObjectId,
        String checksum,
        long sizeBytes,
        boolean alreadyStored
    ) {
    }

    public record FinalizationTarget(
        String sessionId,
        Long projectId,
        Long userId,
        Long entryId,
        Long targetDirectoryId,
        String requestedRelativePath,
        String originalName,
        String declaredContentType,
        long declaredSizeBytes,
        String declaredChecksum,
        String conflictAction,
        String uploadIntent,
        Long expectedTargetFileRowVersion,
        String sessionStatus,
        String entryState,
        int partCount,
        long chunkSizeBytes,
        Instant expiresAt
    ) {
        public FinalizationTarget(
            String sessionId,
            Long projectId,
            Long userId,
            Long entryId,
            Long targetDirectoryId,
            String requestedRelativePath,
            String originalName,
            String declaredContentType,
            long declaredSizeBytes,
            String declaredChecksum,
            String conflictAction,
            String sessionStatus,
            String entryState,
            int partCount,
            long chunkSizeBytes,
            Instant expiresAt
        ) {
            this(
                sessionId, projectId, userId, entryId, targetDirectoryId,
                requestedRelativePath, originalName, declaredContentType,
                declaredSizeBytes, declaredChecksum, conflictAction, "ORDINARY",
                null, sessionStatus, entryState, partCount, chunkSizeBytes,
                expiresAt
            );
        }
    }

    public record FinalizationClaim(
        FinalizationTarget target,
        List<StorageService.ResumableUploadPartReference> parts
    ) {
    }

    public record ComposedObjectReceipt(Long storageObjectId, String state) {
    }

    public record CommitClaim(
        FinalizationTarget target,
        Long storageObjectId,
        StorageService.ObjectWriteResult object,
        Long conflictFileId
    ) {
    }

    private record CommitEntryReference(Long storageObjectId, Long targetFileId) {
    }

    private record SessionEntryState(Long entryId, String state) {
    }

    private record StoredSession(
        String id,
        Long projectId,
        Long userId,
        String requestDigest,
        String status,
        Instant expiresAt
    ) {
    }
}
