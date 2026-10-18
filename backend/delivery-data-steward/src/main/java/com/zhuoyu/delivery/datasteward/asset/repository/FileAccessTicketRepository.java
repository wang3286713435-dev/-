package com.zhuoyu.delivery.datasteward.asset.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class FileAccessTicketRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public FileAccessTicketRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insert(String ticket, Long fileId, Long projectId, Long userId,
                        String action, String traceId, String downloadMode,
                        Long sourceObjectVersionId, Instant expiresAt) {
        String sql = """
            INSERT INTO data_file_access_tickets (
                ticket, file_id, project_id, user_id, action, trace_id,
                download_mode, status, read_policy, source_object_version_id, expires_at
            )
            VALUES (
                :ticket, :fileId, :projectId, :userId, :action, :traceId,
                :downloadMode, 'ACTIVE', 'OBJECT_VERSION_PINNED',
                :sourceObjectVersionId, :expiresAt
            )
            """;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("ticket", ticket)
            .addValue("fileId", fileId)
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("action", action)
            .addValue("traceId", traceId)
            .addValue("downloadMode", downloadMode)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("expiresAt", Timestamp.from(expiresAt)), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Long insertMobile(
        String ticketDigest,
        Long fileId,
        Long projectId,
        Long userId,
        String action,
        String sessionBinding,
        Long sourceObjectVersionId,
        Instant expiresAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_access_tickets (
                ticket, file_id, project_id, user_id, action,
                trace_id, download_mode, status, read_policy,
                source_object_version_id, expires_at
            )
            VALUES (
                :ticketDigest, :fileId, :projectId, :userId, :action,
                :sessionBinding, 'MOBILE_OPAQUE', 'ACTIVE', 'MOBILE_MINIO_ONLY',
                :sourceObjectVersionId, :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("ticketDigest", ticketDigest)
            .addValue("fileId", fileId)
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("action", action)
            .addValue("sessionBinding", sessionBinding)
            .addValue("sourceObjectVersionId", sourceObjectVersionId)
            .addValue("expiresAt", Timestamp.from(expiresAt)), keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Long insertLegacyNas(
        String ticket,
        Long fileId,
        Long projectId,
        Long userId,
        String traceId,
        String downloadMode,
        Long sourceBindingId,
        Long sourceBindingRowVersion,
        Long sourceSnapshotSizeBytes,
        Long sourceSnapshotMtimeMillis,
        Instant expiresAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO data_file_access_tickets (
                ticket, file_id, project_id, user_id, action, trace_id,
                download_mode, status, read_policy,
                source_binding_id, source_binding_row_version,
                source_snapshot_size_bytes, source_snapshot_mtime_millis,
                expires_at
            ) VALUES (
                :ticket, :fileId, :projectId, :userId, 'DOWNLOAD', :traceId,
                :downloadMode, 'ACTIVE', 'LEGACY_NAS_PINNED',
                :sourceBindingId, :sourceBindingRowVersion,
                :sourceSnapshotSizeBytes, :sourceSnapshotMtimeMillis,
                :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("ticket", ticket)
            .addValue("fileId", fileId)
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("traceId", traceId)
            .addValue("downloadMode", downloadMode)
            .addValue("sourceBindingId", sourceBindingId)
            .addValue("sourceBindingRowVersion", sourceBindingRowVersion)
            .addValue("sourceSnapshotSizeBytes", sourceSnapshotSizeBytes)
            .addValue("sourceSnapshotMtimeMillis", sourceSnapshotMtimeMillis)
            .addValue("expiresAt", Timestamp.from(expiresAt)), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Optional<AccessTicketRow> findByTicket(String ticket) {
        var rows = jdbcTemplate.query("""
            SELECT access_ticket.id, access_ticket.ticket, access_ticket.file_id,
                   access_ticket.project_id, access_ticket.user_id, access_ticket.action,
                   access_ticket.trace_id, access_ticket.download_mode, access_ticket.status,
                   access_ticket.read_policy, access_ticket.source_object_version_id,
                   access_ticket.source_binding_id,
                   access_ticket.source_binding_row_version,
                   access_ticket.source_snapshot_size_bytes,
                   access_ticket.source_snapshot_mtime_millis,
                   COALESCE(object_version.checksum, storage_object.checksum) AS source_object_checksum,
                   access_ticket.expires_at, access_ticket.used_at, access_ticket.created_at
            FROM data_file_access_tickets access_ticket
            LEFT JOIN data_file_object_versions object_version
              ON object_version.id = access_ticket.source_object_version_id
             AND object_version.file_id = access_ticket.file_id
            LEFT JOIN data_storage_objects storage_object
              ON storage_object.id = object_version.storage_object_id
            WHERE access_ticket.ticket = :ticket
            """, new MapSqlParameterSource("ticket", ticket), (rs, rowNum) -> {
                Timestamp expiresAt = rs.getTimestamp("expires_at");
                Timestamp usedAt = rs.getTimestamp("used_at");
                Timestamp createdAt = rs.getTimestamp("created_at");
                return new AccessTicketRow(
                    rs.getLong("id"),
                    rs.getString("ticket"),
                    rs.getLong("file_id"),
                    rs.getLong("project_id"),
                    rs.getLong("user_id"),
                    rs.getString("action"),
                    rs.getString("trace_id"),
                    rs.getString("download_mode"),
                    rs.getString("status"),
                    rs.getString("read_policy"),
                    rs.getObject("source_object_version_id", Long.class),
                    rs.getObject("source_binding_id", Long.class),
                    rs.getObject("source_binding_row_version", Long.class),
                    rs.getObject("source_snapshot_size_bytes", Long.class),
                    rs.getObject("source_snapshot_mtime_millis", Long.class),
                    rs.getString("source_object_checksum"),
                    expiresAt == null ? null : expiresAt.toInstant(),
                    usedAt == null ? null : usedAt.toInstant(),
                    createdAt == null ? null : createdAt.toInstant()
                );
            });
        return rows.stream().findFirst();
    }

    public Optional<MobileAccessTicketRow> findMobileByTicketDigest(String ticketDigest) {
        var rows = jdbcTemplate.query("""
            SELECT id, file_id, project_id, user_id, action, trace_id,
                   status, read_policy, source_object_version_id, expires_at
            FROM data_file_access_tickets
            WHERE ticket = :ticketDigest
              AND read_policy = 'MOBILE_MINIO_ONLY'
            """, new MapSqlParameterSource("ticketDigest", ticketDigest), (rs, rowNum) -> {
                Timestamp expiresAt = rs.getTimestamp("expires_at");
                return new MobileAccessTicketRow(
                    rs.getLong("id"),
                    rs.getLong("file_id"),
                    rs.getLong("project_id"),
                    rs.getLong("user_id"),
                    rs.getString("action"),
                    rs.getString("trace_id"),
                    rs.getString("status"),
                    rs.getString("read_policy"),
                    rs.getObject("source_object_version_id", Long.class),
                    expiresAt == null ? null : expiresAt.toInstant()
                );
            });
        return rows.stream().findFirst();
    }

    public void markUsed(Long id) {
        jdbcTemplate.update("""
            UPDATE data_file_access_tickets
            SET used_at = CURRENT_TIMESTAMP
            WHERE id = :id
            """, new MapSqlParameterSource("id", id));
    }

    public void markExpired(Long id) {
        jdbcTemplate.update("""
            UPDATE data_file_access_tickets
            SET status = 'EXPIRED'
            WHERE id = :id AND status = 'ACTIVE'
            """, new MapSqlParameterSource("id", id));
    }

    public record AccessTicketRow(
        Long id,
        String ticket,
        Long fileId,
        Long projectId,
        Long userId,
        String action,
        String traceId,
        String downloadMode,
        String status,
        String readPolicy,
        Long sourceObjectVersionId,
        Long sourceBindingId,
        Long sourceBindingRowVersion,
        Long sourceSnapshotSizeBytes,
        Long sourceSnapshotMtimeMillis,
        String sourceObjectChecksum,
        Instant expiresAt,
        Instant usedAt,
        Instant createdAt
    ) {
    }

    public record MobileAccessTicketRow(
        Long id,
        Long fileId,
        Long projectId,
        Long userId,
        String action,
        String sessionBinding,
        String status,
        String readPolicy,
        Long sourceObjectVersionId,
        Instant expiresAt
    ) {
    }
}
