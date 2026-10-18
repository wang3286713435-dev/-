package com.zhuoyu.delivery.collaboration.modelupload.repository;

import com.zhuoyu.delivery.collaboration.modelupload.domain.ModelUploadSession;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcModelUploadSessionRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcModelUploadSessionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ModelUploadSession> findByIdempotency(
        Long projectId,
        Long memberId,
        String idempotencyKey
    ) {
        return query("""
            project_id = :projectId
            AND member_id = :memberId
            AND idempotency_key = :idempotencyKey
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("idempotencyKey", idempotencyKey)).stream().findFirst();
    }

    public Optional<ModelUploadSession> findByProjectAndId(Long projectId, String sessionId) {
        return query("""
            project_id = :projectId
            AND id = :sessionId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sessionId", sessionId)).stream().findFirst();
    }

    public Optional<ModelUploadSession> findByProjectAndIdForUpdate(Long projectId, String sessionId) {
        return query("""
            project_id = :projectId
            AND id = :sessionId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("sessionId", sessionId), true).stream().findFirst();
    }

    public void insert(ModelUploadSession session) {
        jdbcTemplate.update("""
            INSERT INTO collab_model_upload_sessions (
                id, project_id, model_id, member_id, user_id, member_auth_version,
                workspace_session_id, idempotency_key, request_digest, model_name,
                section_node_id, remark, declared_name, declared_content_type,
                declared_size_bytes, client_checksum, upload_ticket_hash,
                upload_ticket_expires_at, staging_object_id, status, expires_at,
                uploaded_at, finalized_at, aborted_at
            ) VALUES (
                :id, :projectId, :modelId, :memberId, :userId, :memberAuthVersion,
                :workspaceSessionId, :idempotencyKey, :requestDigest, :modelName,
                :sectionNodeId, :remark, :declaredName, :declaredContentType,
                :declaredSizeBytes, :clientChecksum, :uploadTicketHash,
                :uploadTicketExpiresAt, :stagingObjectId, :status, :expiresAt,
                :uploadedAt, :finalizedAt, :abortedAt
            )
            """, sessionParameters(session));
    }

    public boolean consumeTicket(ModelUploadSession session, String ticketHash, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_model_upload_sessions
            SET upload_ticket_expires_at = :now,
                updated_at = :now
            WHERE id = :sessionId
              AND project_id = :projectId
              AND member_id = :memberId
              AND user_id = :userId
              AND member_auth_version = :memberAuthVersion
              AND workspace_session_id = :workspaceSessionId
              AND status = 'PREPARED'
              AND staging_object_id IS NULL
              AND upload_ticket_hash = :ticketHash
              AND upload_ticket_expires_at > :now
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("sessionId", session.id())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("userId", session.userId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("workspaceSessionId", session.workspaceSessionId())
            .addValue("ticketHash", ticketHash)
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    public boolean rotatePreparedTicket(
        ModelUploadSession session,
        String ticketHash,
        Instant expiresAt,
        Instant now
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_model_upload_sessions
            SET upload_ticket_hash = :ticketHash,
                upload_ticket_expires_at = :expiresAt,
                expires_at = :expiresAt,
                updated_at = :now
            WHERE id = :sessionId
              AND project_id = :projectId
              AND member_id = :memberId
              AND user_id = :userId
              AND member_auth_version = :memberAuthVersion
              AND workspace_session_id = :workspaceSessionId
              AND request_digest = :requestDigest
              AND upload_ticket_hash = :expectedTicketHash
              AND upload_ticket_expires_at > :now
              AND status = 'PREPARED'
              AND staging_object_id IS NULL
              AND expires_at > :now
            """, new MapSqlParameterSource()
            .addValue("sessionId", session.id())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("userId", session.userId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("workspaceSessionId", session.workspaceSessionId())
            .addValue("requestDigest", session.requestDigest())
            .addValue("expectedTicketHash", session.uploadTicketHash())
            .addValue("ticketHash", ticketHash)
            .addValue("expiresAt", Timestamp.from(expiresAt))
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    public boolean abortIfOpen(ModelUploadSession session, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_model_upload_sessions
            SET status = 'ABORTED',
                aborted_at = :now,
                upload_ticket_expires_at = :now,
                updated_at = :now
            WHERE id = :sessionId
              AND project_id = :projectId
              AND member_id = :memberId
              AND user_id = :userId
              AND member_auth_version = :memberAuthVersion
              AND workspace_session_id = :workspaceSessionId
              AND status IN ('PREPARED', 'UPLOADED')
            """, new MapSqlParameterSource()
            .addValue("sessionId", session.id())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("userId", session.userId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("workspaceSessionId", session.workspaceSessionId())
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    public int expireDue(Instant now) {
        return jdbcTemplate.update("""
            UPDATE collab_model_upload_sessions
            SET status = 'EXPIRED',
                upload_ticket_expires_at = :now,
                updated_at = :now
            WHERE status IN ('PREPARED', 'UPLOADED')
              AND expires_at <= :now
            """, new MapSqlParameterSource("now", Timestamp.from(now)));
    }

    public List<String> findCleanupCandidateIds(int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        return jdbcTemplate.query("""
            SELECT id
            FROM collab_model_upload_sessions
            WHERE status IN ('ABORTED', 'EXPIRED')
              AND staging_object_id IS NOT NULL
            ORDER BY updated_at, id
            LIMIT :limit
            """, new MapSqlParameterSource("limit", boundedLimit),
            (rs, rowNum) -> rs.getString("id"));
    }

    private List<ModelUploadSession> query(String predicate, MapSqlParameterSource parameters) {
        return query(predicate, parameters, false);
    }

    private List<ModelUploadSession> query(
        String predicate,
        MapSqlParameterSource parameters,
        boolean forUpdate
    ) {
        return jdbcTemplate.query("""
            SELECT id, project_id, model_id, member_id, user_id, member_auth_version,
                   workspace_session_id, idempotency_key, request_digest, model_name,
                   section_node_id, remark, declared_name, declared_content_type,
                   declared_size_bytes, client_checksum, upload_ticket_hash,
                   upload_ticket_expires_at, staging_object_id, status, expires_at,
                   uploaded_at, finalized_at, aborted_at
            FROM collab_model_upload_sessions
            WHERE """ + " " + predicate + " LIMIT 1" + (forUpdate ? " FOR UPDATE" : ""),
            parameters, (rs, rowNum) -> new ModelUploadSession(
            rs.getString("id"),
            rs.getLong("project_id"),
            rs.getObject("model_id", Long.class),
            rs.getLong("member_id"),
            rs.getLong("user_id"),
            rs.getLong("member_auth_version"),
            rs.getLong("workspace_session_id"),
            rs.getString("idempotency_key"),
            rs.getString("request_digest"),
            rs.getString("model_name"),
            rs.getObject("section_node_id", Long.class),
            rs.getString("remark"),
            rs.getString("declared_name"),
            rs.getString("declared_content_type"),
            rs.getLong("declared_size_bytes"),
            rs.getString("client_checksum"),
            rs.getString("upload_ticket_hash"),
            instant(rs.getTimestamp("upload_ticket_expires_at")),
            rs.getObject("staging_object_id", Long.class),
            ModelUploadSession.Status.valueOf(rs.getString("status")),
            instant(rs.getTimestamp("expires_at")),
            instant(rs.getTimestamp("uploaded_at")),
            instant(rs.getTimestamp("finalized_at")),
            instant(rs.getTimestamp("aborted_at"))
        ));
    }

    private static MapSqlParameterSource sessionParameters(ModelUploadSession session) {
        return new MapSqlParameterSource()
            .addValue("id", session.id())
            .addValue("projectId", session.projectId())
            .addValue("modelId", session.modelId())
            .addValue("memberId", session.memberId())
            .addValue("userId", session.userId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("workspaceSessionId", session.workspaceSessionId())
            .addValue("idempotencyKey", session.idempotencyKey())
            .addValue("requestDigest", session.requestDigest())
            .addValue("modelName", session.modelName())
            .addValue("sectionNodeId", session.sectionNodeId())
            .addValue("remark", session.remark())
            .addValue("declaredName", session.declaredName())
            .addValue("declaredContentType", session.declaredContentType())
            .addValue("declaredSizeBytes", session.declaredSizeBytes())
            .addValue("clientChecksum", session.clientChecksum())
            .addValue("uploadTicketHash", session.uploadTicketHash())
            .addValue("uploadTicketExpiresAt", timestamp(session.uploadTicketExpiresAt()))
            .addValue("stagingObjectId", session.stagingObjectId())
            .addValue("status", session.status().name())
            .addValue("expiresAt", timestamp(session.expiresAt()))
            .addValue("uploadedAt", timestamp(session.uploadedAt()))
            .addValue("finalizedAt", timestamp(session.finalizedAt()))
            .addValue("abortedAt", timestamp(session.abortedAt()));
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
