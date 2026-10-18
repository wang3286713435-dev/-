package com.zhuoyu.delivery.datasteward.revision;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class FileRevisionRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public FileRevisionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<RevisionRecord> findBySourceUploadSession(String sourceUploadSessionId) {
        return queryRevision("r.source_upload_session_id = :sourceUploadSessionId",
            new MapSqlParameterSource("sourceUploadSessionId", sourceUploadSessionId)).stream().findFirst();
    }

    public Optional<RevisionRecord> findById(Long projectId, Long fileId, Long revisionId) {
        return queryRevision("r.project_id = :projectId AND r.file_id = :fileId AND r.id = :revisionId",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("fileId", fileId)
                .addValue("revisionId", revisionId)).stream().findFirst();
    }

    public List<RevisionRecord> listByFile(Long projectId, Long fileId) {
        return queryRevisions("r.project_id = :projectId AND r.file_id = :fileId",
            new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("fileId", fileId),
            " ORDER BY r.revision_no DESC, r.id DESC");
    }

    public FileState lockFile(Long projectId, Long fileId) {
        List<FileState> rows = jdbcTemplate.query("""
            SELECT f.project_id, f.id AS file_id, f.current_revision_id,
                   f.row_version, f.file_kind,
                   EXISTS (
                       SELECT 1
                       FROM data_model_integrations mi
                       WHERE mi.project_id = f.project_id
                         AND mi.model_file_id = f.id
                   ) AS model_managed
            FROM data_file_resources f
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
              AND f.delete_token = 0
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), (rs, rowNum) -> new FileState(
                rs.getLong("project_id"),
                rs.getLong("file_id"),
                rs.getObject("current_revision_id", Long.class),
                rs.getLong("row_version"),
                rs.getString("file_kind"),
                rs.getBoolean("model_managed")
            ));
        return rows.stream().findFirst().orElse(null);
    }

    public Optional<Long> lockReadableObjectVersion(Long projectId, Long fileId, Long revisionId) {
        return jdbcTemplate.query("""
            SELECT ov.id
            FROM data_file_revisions r
            JOIN data_file_revision_objects binding
              ON binding.project_id = r.project_id
             AND binding.file_id = r.file_id
             AND binding.revision_id = r.id
             AND binding.current_read = 1
             AND binding.retired_at IS NULL
            JOIN data_file_object_versions ov
              ON ov.file_id = r.file_id
             AND ov.id = binding.object_version_id
             AND ov.deleted = 0
             AND ov.delete_token = 0
             AND ov.storage_state = 'OBJECT_STORED'
            JOIN data_storage_objects storage_object
              ON storage_object.id = ov.storage_object_id
             AND storage_object.deleted = 0
             AND storage_object.delete_token = 0
             AND storage_object.storage_state = 'OBJECT_STORED'
            WHERE r.project_id = :projectId
              AND r.file_id = :fileId
              AND r.id = :revisionId
              AND r.status = 'READY'
              AND REPLACE(LOWER(r.checksum), 'sha256:', '') =
                  REPLACE(LOWER(ov.checksum), 'sha256:', '')
              AND REPLACE(LOWER(ov.checksum), 'sha256:', '') =
                  REPLACE(LOWER(storage_object.checksum), 'sha256:', '')
              AND r.size_bytes = ov.size_bytes
              AND ov.size_bytes = storage_object.size_bytes
            FOR UPDATE
            """, revisionParams(projectId, fileId, revisionId),
            (rs, rowNum) -> rs.getLong("id")).stream().findFirst();
    }

    public void lockRevision(Long projectId, Long fileId, Long revisionId) {
        List<Long> rows = jdbcTemplate.query("""
            SELECT id
            FROM data_file_revisions
            WHERE project_id = :projectId AND file_id = :fileId AND id = :revisionId
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId), (rs, rowNum) -> rs.getLong("id"));
        if (rows.size() != 1) {
            throw new IllegalStateException("Revision does not exist");
        }
    }

    public int nextRevisionNo(Long projectId, Long fileId) {
        Integer value = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(revision_no), 0) + 1
            FROM data_file_revisions
            WHERE project_id = :projectId AND file_id = :fileId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), Integer.class);
        return value == null ? 1 : value;
    }

    public Long insert(CreateRevision revision) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label, supersedes_revision_id,
                source_upload_session_id, original_name, mime_type, size_bytes, checksum,
                remark, status, uploaded_by, uploaded_at, processed_at
            ) VALUES (
                :projectId, :fileId, :revisionNo, :versionLabel, :supersedesRevisionId,
                :sourceUploadSessionId, :originalName, :mimeType, :sizeBytes, :checksum,
                :remark, :status, :uploadedBy, :uploadedAt,
                CASE WHEN :status = 'READY' THEN :uploadedAt ELSE NULL END
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", revision.projectId())
            .addValue("fileId", revision.fileId())
            .addValue("revisionNo", revision.revisionNo())
            .addValue("versionLabel", revision.versionLabel())
            .addValue("supersedesRevisionId", revision.supersedesRevisionId())
            .addValue("sourceUploadSessionId", revision.sourceUploadSessionId())
            .addValue("originalName", revision.originalName())
            .addValue("mimeType", revision.mimeType())
            .addValue("sizeBytes", revision.sizeBytes())
            .addValue("checksum", revision.checksum())
            .addValue("remark", revision.remark())
            .addValue("status", revision.status())
            .addValue("uploadedBy", revision.uploadedBy())
            .addValue("uploadedAt", Timestamp.from(revision.uploadedAt())), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void markReady(Long projectId, Long fileId, Long revisionId) {
        jdbcTemplate.update("""
            UPDATE data_file_revisions
            SET status = 'READY', failure_code = NULL, failure_message = NULL,
                processed_at = CURRENT_TIMESTAMP
            WHERE project_id = :projectId AND file_id = :fileId AND id = :revisionId
            """, revisionParams(projectId, fileId, revisionId));
    }

    public void markFailed(Long projectId, Long fileId, Long revisionId, String code, String message) {
        jdbcTemplate.update("""
            UPDATE data_file_revisions
            SET status = 'FAILED', failure_code = :code, failure_message = :message,
                processed_at = CURRENT_TIMESTAMP
            WHERE project_id = :projectId AND file_id = :fileId AND id = :revisionId
            """, revisionParams(projectId, fileId, revisionId)
            .addValue("code", code)
            .addValue("message", message));
    }

    public void updateCurrentRevision(Long projectId, Long fileId, Long revisionId, Long operatorId) {
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET current_revision_id = :revisionId,
                version_no = (SELECT version_label FROM data_file_revisions WHERE id = :revisionId),
                updated_by = :operatorId,
                row_version = row_version + 1,
                current_revision_epoch = current_revision_epoch + 1
            WHERE project_id = :projectId AND id = :fileId AND deleted = 0
            """, revisionParams(projectId, fileId, revisionId).addValue("operatorId", operatorId));
    }

    public int activateObjectVersion(Long fileId, Long objectVersionId, Long operatorId) {
        return jdbcTemplate.update("""
            UPDATE data_file_object_versions
            SET active = CASE WHEN id = :objectVersionId THEN 1 ELSE 0 END,
                updated_by = :operatorId
            WHERE file_id = :fileId
              AND deleted = 0
              AND delete_token = 0
              AND (
                  (id = :objectVersionId AND active <> 1)
                  OR (id <> :objectVersionId AND active <> 0)
              )
            """, new MapSqlParameterSource()
            .addValue("fileId", fileId)
            .addValue("objectVersionId", objectVersionId)
            .addValue("operatorId", operatorId));
    }

    public int switchCurrentRevision(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long expectedFileRowVersion,
        Long operatorId
    ) {
        return jdbcTemplate.update("""
            UPDATE data_file_resources f
            JOIN data_file_revisions r
              ON r.project_id = f.project_id
             AND r.file_id = f.id
             AND r.id = :revisionId
             AND r.status = 'READY'
            SET f.current_revision_id = r.id,
                f.version_no = r.version_label,
                f.mime_type = r.mime_type,
                f.size_bytes = r.size_bytes,
                f.checksum = r.checksum,
                f.updated_by = :operatorId,
                f.row_version = f.row_version + 1,
                f.current_revision_epoch = f.current_revision_epoch + 1
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
              AND f.delete_token = 0
              AND f.file_kind <> 'MODEL'
              AND f.row_version = :expectedFileRowVersion
              AND NOT EXISTS (
                  SELECT 1
                  FROM data_model_integrations mi
                  WHERE mi.project_id = f.project_id
                    AND mi.model_file_id = f.id
              )
            """, revisionParams(projectId, fileId, revisionId)
            .addValue("expectedFileRowVersion", expectedFileRowVersion)
            .addValue("operatorId", operatorId));
    }

    public void recordSwitchAudit(
        Long projectId,
        Long fileId,
        Long previousRevisionId,
        Long revisionId,
        Long expectedFileRowVersion,
        Long resultingFileRowVersion,
        Long objectVersionId,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            INSERT INTO core_audit_logs (
                project_id, module_code, action_code, target_type, target_id,
                operator_id, details_json
            ) VALUES (
                :projectId, 'data-steward', 'data.file.revision.switch-current',
                'FILE_RESOURCE', :targetId, :operatorId,
                JSON_OBJECT(
                    'previousRevisionId', :previousRevisionId,
                    'revisionId', :revisionId,
                    'objectVersionId', :objectVersionId,
                    'expectedFileRowVersion', :expectedFileRowVersion,
                    'resultingFileRowVersion', :resultingFileRowVersion
                )
            )
            """, switchLedgerParams(projectId, fileId, previousRevisionId, revisionId,
            expectedFileRowVersion, resultingFileRowVersion, objectVersionId, operatorId));
    }

    public void recordSwitchEvent(
        Long projectId,
        Long fileId,
        Long previousRevisionId,
        Long revisionId,
        Long expectedFileRowVersion,
        Long resultingFileRowVersion,
        Long objectVersionId,
        Long operatorId
    ) {
        jdbcTemplate.update("""
            INSERT INTO data_asset_events (
                event_type, project_id, aggregate_type, aggregate_id, action_code,
                operator_id, source_type, summary, payload_json
            ) VALUES (
                'FILE', :projectId, 'FILE_RESOURCE', :targetId,
                'switch_current_revision', :operatorId, 'API',
                'Ordinary file current revision switched',
                JSON_OBJECT(
                    'previousRevisionId', :previousRevisionId,
                    'revisionId', :revisionId,
                    'objectVersionId', :objectVersionId,
                    'expectedFileRowVersion', :expectedFileRowVersion,
                    'resultingFileRowVersion', :resultingFileRowVersion
                )
            )
            """, switchLedgerParams(projectId, fileId, previousRevisionId, revisionId,
            expectedFileRowVersion, resultingFileRowVersion, objectVersionId, operatorId));
    }

    public void appendNote(Long projectId, Long revisionId, String note, Long userId) {
        jdbcTemplate.update("""
            INSERT INTO data_file_revision_notes (project_id, revision_id, note_text, created_by)
            VALUES (:projectId, :revisionId, :note, :userId)
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("revisionId", revisionId)
            .addValue("note", note)
            .addValue("userId", userId));
    }

    private List<RevisionRecord> queryRevision(String predicate, MapSqlParameterSource parameters) {
        return queryRevisions(predicate, parameters, " LIMIT 1");
    }

    private List<RevisionRecord> queryRevisions(
        String predicate,
        MapSqlParameterSource parameters,
        String suffix
    ) {
        return jdbcTemplate.query("""
            SELECT r.id, r.project_id, r.file_id, r.revision_no, r.version_label,
                   r.supersedes_revision_id, r.source_upload_session_id, r.original_name,
                   r.mime_type, r.size_bytes, r.checksum, r.remark, r.status,
                   r.failure_code, r.failure_message, r.uploaded_by, r.uploaded_at,
                   r.processed_at
            FROM data_file_revisions r
            WHERE """ + " " + predicate + suffix, parameters, (rs, rowNum) -> new RevisionRecord(
            rs.getLong("id"),
            rs.getLong("project_id"),
            rs.getLong("file_id"),
            rs.getInt("revision_no"),
            rs.getString("version_label"),
            rs.getObject("supersedes_revision_id", Long.class),
            rs.getString("source_upload_session_id"),
            rs.getString("original_name"),
            rs.getString("mime_type"),
            rs.getLong("size_bytes"),
            rs.getString("checksum"),
            rs.getString("remark"),
            rs.getString("status"),
            rs.getString("failure_code"),
            rs.getString("failure_message"),
            rs.getObject("uploaded_by", Long.class),
            rs.getTimestamp("uploaded_at").toInstant(),
            toInstant(rs.getTimestamp("processed_at"))
        ));
    }

    private MapSqlParameterSource revisionParams(Long projectId, Long fileId, Long revisionId) {
        return new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId);
    }

    private MapSqlParameterSource switchLedgerParams(
        Long projectId,
        Long fileId,
        Long previousRevisionId,
        Long revisionId,
        Long expectedFileRowVersion,
        Long resultingFileRowVersion,
        Long objectVersionId,
        Long operatorId
    ) {
        return revisionParams(projectId, fileId, revisionId)
            .addValue("targetId", String.valueOf(fileId))
            .addValue("previousRevisionId", previousRevisionId)
            .addValue("expectedFileRowVersion", expectedFileRowVersion)
            .addValue("resultingFileRowVersion", resultingFileRowVersion)
            .addValue("objectVersionId", objectVersionId)
            .addValue("operatorId", operatorId);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record FileState(
        Long projectId,
        Long fileId,
        Long currentRevisionId,
        Long rowVersion,
        String fileKind,
        boolean modelManaged
    ) {

        public FileState(Long projectId, Long fileId, Long currentRevisionId) {
            this(projectId, fileId, currentRevisionId, null, null, false);
        }
    }

    public record CreateRevision(
        Long projectId,
        Long fileId,
        int revisionNo,
        String versionLabel,
        Long supersedesRevisionId,
        String sourceUploadSessionId,
        String originalName,
        String mimeType,
        long sizeBytes,
        String checksum,
        String remark,
        String status,
        Long uploadedBy,
        Instant uploadedAt
    ) {
    }

    public record RevisionRecord(
        Long id,
        Long projectId,
        Long fileId,
        int revisionNo,
        String versionLabel,
        Long supersedesRevisionId,
        String sourceUploadSessionId,
        String originalName,
        String mimeType,
        long sizeBytes,
        String checksum,
        String remark,
        String status,
        String failureCode,
        String failureMessage,
        Long uploadedBy,
        Instant uploadedAt,
        Instant processedAt
    ) {
    }
}
