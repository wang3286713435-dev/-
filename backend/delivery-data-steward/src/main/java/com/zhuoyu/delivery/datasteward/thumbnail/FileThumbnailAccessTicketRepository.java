package com.zhuoyu.delivery.datasteward.thumbnail;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class FileThumbnailAccessTicketRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public FileThumbnailAccessTicketRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(IssueRow row) {
        MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("handleHash", row.handleHash())
            .addValue("surface", row.surface())
            .addValue("userId", row.userId())
            .addValue("sessionId", row.sessionId())
            .addValue("memberId", row.memberId())
            .addValue("memberAuthVersion", row.memberAuthVersion())
            .addValue("projectId", row.projectId())
            .addValue("fileId", row.fileId())
            .addValue("opaqueFileId", row.opaqueFileId())
            .addValue("revisionId", row.revisionId())
            .addValue("opaqueRevisionId", row.opaqueRevisionId())
            .addValue("sourceObjectVersionId", row.sourceObjectVersionId())
            .addValue("bindingId", row.bindingId())
            .addValue("bindingRowVersion", row.bindingRowVersion())
            .addValue("thumbnailStorageObjectId", row.thumbnailStorageObjectId())
            .addValue("sourceType", row.sourceType())
            .addValue("sourceReferenceId", row.sourceReferenceId())
            .addValue("contentType", row.contentType())
            .addValue("checksum", row.checksum())
            .addValue("sizeBytes", row.sizeBytes())
            .addValue("expiresAt", Timestamp.from(row.expiresAt()));
        jdbc.update("""
            INSERT INTO data_file_thumbnail_access_tickets (
                handle_hash, surface, user_id, session_id, member_id,
                member_auth_version, project_id, file_id, opaque_file_id,
                revision_id, opaque_revision_id, source_object_version_id,
                binding_id, binding_row_version, thumbnail_storage_object_id,
                source_type, source_reference_id, content_type, checksum,
                size_bytes, status, expires_at
            ) VALUES (
                :handleHash, :surface, :userId, :sessionId, :memberId,
                :memberAuthVersion, :projectId, :fileId, :opaqueFileId,
                :revisionId, :opaqueRevisionId, :sourceObjectVersionId,
                :bindingId, :bindingRowVersion, :thumbnailStorageObjectId,
                :sourceType, :sourceReferenceId, :contentType, :checksum,
                :sizeBytes, 'ACTIVE', :expiresAt
            )
            """, params);
    }

    public Optional<TicketRow> findForUpdate(String handleHash) {
        return jdbc.query("""
            SELECT id, handle_hash, surface, user_id, session_id, member_id,
                   member_auth_version, project_id, file_id, opaque_file_id,
                   revision_id, opaque_revision_id, source_object_version_id,
                   binding_id, binding_row_version, thumbnail_storage_object_id,
                   source_type, source_reference_id, content_type, checksum,
                   size_bytes, status, expires_at, last_used_at
            FROM data_file_thumbnail_access_tickets
            WHERE handle_hash = :handleHash
            FOR UPDATE
            """, Map.of("handleHash", handleHash), (rs, rowNum) -> new TicketRow(
                rs.getLong("id"), rs.getString("handle_hash"), rs.getString("surface"),
                rs.getLong("user_id"), rs.getLong("session_id"),
                nullableLong(rs, "member_id"), rs.getLong("member_auth_version"),
                rs.getLong("project_id"), rs.getLong("file_id"),
                rs.getString("opaque_file_id"), rs.getLong("revision_id"),
                rs.getString("opaque_revision_id"),
                rs.getLong("source_object_version_id"), rs.getLong("binding_id"),
                rs.getLong("binding_row_version"),
                rs.getLong("thumbnail_storage_object_id"), rs.getString("source_type"),
                rs.getLong("source_reference_id"), rs.getString("content_type"),
                rs.getString("checksum"), rs.getLong("size_bytes"),
                rs.getString("status"), rs.getTimestamp("expires_at").toInstant(),
                rs.getTimestamp("last_used_at") == null
                    ? null : rs.getTimestamp("last_used_at").toInstant()
            )).stream().findFirst();
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column)
        throws java.sql.SQLException {
        Number value = (Number) rs.getObject(column);
        return value == null ? null : value.longValue();
    }

    public void markExpired(Long id) {
        jdbc.update("""
            UPDATE data_file_thumbnail_access_tickets
            SET status = 'EXPIRED', revoked_at = CURRENT_TIMESTAMP(6)
            WHERE id = :id AND status = 'ACTIVE'
            """, Map.of("id", id));
    }

    public void markUsed(Long id, Instant now) {
        jdbc.update("""
            UPDATE data_file_thumbnail_access_tickets
            SET last_used_at = :now
            WHERE id = :id AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("now", Timestamp.from(now)));
    }

    public record IssueRow(
        String handleHash,
        String surface,
        Long userId,
        Long sessionId,
        Long memberId,
        long memberAuthVersion,
        Long projectId,
        Long fileId,
        String opaqueFileId,
        Long revisionId,
        String opaqueRevisionId,
        Long sourceObjectVersionId,
        Long bindingId,
        long bindingRowVersion,
        Long thumbnailStorageObjectId,
        String sourceType,
        Long sourceReferenceId,
        String contentType,
        String checksum,
        Long sizeBytes,
        Instant expiresAt
    ) {
    }

    public record TicketRow(
        Long id,
        String handleHash,
        String surface,
        Long userId,
        Long sessionId,
        Long memberId,
        long memberAuthVersion,
        Long projectId,
        Long fileId,
        String opaqueFileId,
        Long revisionId,
        String opaqueRevisionId,
        Long sourceObjectVersionId,
        Long bindingId,
        long bindingRowVersion,
        Long thumbnailStorageObjectId,
        String sourceType,
        Long sourceReferenceId,
        String contentType,
        String checksum,
        Long sizeBytes,
        String status,
        Instant expiresAt,
        Instant lastUsedAt
    ) {
    }
}
