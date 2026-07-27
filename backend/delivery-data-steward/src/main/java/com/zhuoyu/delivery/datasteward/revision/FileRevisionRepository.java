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

    public FileState lockFile(Long projectId, Long fileId) {
        List<FileState> rows = jdbcTemplate.query("""
            SELECT f.project_id, f.id AS file_id, f.current_revision_id
            FROM data_file_resources f
            WHERE f.project_id = :projectId
              AND f.id = :fileId
              AND f.deleted = 0
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), (rs, rowNum) -> new FileState(
                rs.getLong("project_id"),
                rs.getLong("file_id"),
                rs.getObject("current_revision_id", Long.class)
            ));
        return rows.stream().findFirst().orElse(null);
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
                row_version = row_version + 1
            WHERE project_id = :projectId AND id = :fileId AND deleted = 0
            """, revisionParams(projectId, fileId, revisionId).addValue("operatorId", operatorId));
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
        return jdbcTemplate.query("""
            SELECT r.id, r.project_id, r.file_id, r.revision_no, r.version_label,
                   r.supersedes_revision_id, r.source_upload_session_id, r.original_name,
                   r.mime_type, r.size_bytes, r.checksum, r.remark, r.status,
                   r.failure_code, r.failure_message, r.uploaded_by, r.uploaded_at,
                   r.processed_at
            FROM data_file_revisions r
            WHERE """ + " " + predicate + " LIMIT 1", parameters, (rs, rowNum) -> new RevisionRecord(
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

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record FileState(Long projectId, Long fileId, Long currentRevisionId) {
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
