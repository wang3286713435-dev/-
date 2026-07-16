package com.zhuoyu.delivery.collaboration.identity.repository;

import com.zhuoyu.delivery.collaboration.identity.CollaborationIdentityProvider;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectInvitationRepository {

    private static final RowMapper<ProjectInvitation> ROW_MAPPER = ProjectInvitationRepository::map;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ProjectInvitationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insert(NewInvitation invitation) {
        String sql = """
            INSERT INTO collab_project_invitations (
                token_hash, project_id, target_user_id, phone_hash, provider, target,
                job_id, status, expires_at, created_by
            ) VALUES (
                :tokenHash, :projectId, :targetUserId, :phoneHash, :provider, :target,
                :jobId, 'ISSUED', :expiresAt, :createdBy
            )
            """;
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(sql, new MapSqlParameterSource()
            .addValue("tokenHash", invitation.tokenHash())
            .addValue("projectId", invitation.projectId())
            .addValue("targetUserId", invitation.targetUserId())
            .addValue("phoneHash", invitation.phoneHash())
            .addValue("provider", invitation.provider().name())
            .addValue("target", invitation.target())
            .addValue("jobId", invitation.jobId())
            .addValue("expiresAt", Timestamp.from(invitation.expiresAt()))
            .addValue("createdBy", invitation.createdBy()), keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? null : key.longValue();
    }

    public Optional<ProjectInvitation> findForUpdate(String tokenHash) {
        String sql = """
            SELECT id, project_id, target_user_id, phone_hash, provider, target, job_id, status, expires_at, created_by
            FROM collab_project_invitations
            WHERE token_hash = :tokenHash
            FOR UPDATE
            """;
        List<ProjectInvitation> rows = jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("tokenHash", tokenHash),
            ROW_MAPPER
        );
        return rows.stream().findFirst();
    }

    public Optional<ProjectInvitation> findByTokenHash(String tokenHash) {
        String sql = """
            SELECT id, project_id, target_user_id, phone_hash, provider, target, job_id, status, expires_at, created_by
            FROM collab_project_invitations
            WHERE token_hash = :tokenHash
            """;
        List<ProjectInvitation> rows = jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("tokenHash", tokenHash),
            ROW_MAPPER
        );
        return rows.stream().findFirst();
    }

    public boolean markConsumed(Long id, String subjectHash, Instant consumedAt) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_project_invitations
            SET status = 'CONSUMED', consumed_at = :consumedAt, consumed_subject_hash = :subjectHash
            WHERE id = :id AND status = 'ISSUED' AND consumed_at IS NULL
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("subjectHash", subjectHash)
            .addValue("consumedAt", Timestamp.from(consumedAt)));
        return updated == 1;
    }

    private static ProjectInvitation map(ResultSet resultSet, int rowNum) throws SQLException {
        return new ProjectInvitation(
            resultSet.getLong("id"),
            resultSet.getLong("project_id"),
            resultSet.getLong("target_user_id"),
            resultSet.getString("phone_hash"),
            CollaborationIdentityProvider.valueOf(resultSet.getString("provider")),
            resultSet.getString("target"),
            (Long) resultSet.getObject("job_id"),
            resultSet.getString("status"),
            resultSet.getTimestamp("expires_at").toInstant(),
            resultSet.getLong("created_by")
        );
    }

    public record NewInvitation(
        String tokenHash,
        Long projectId,
        Long targetUserId,
        String phoneHash,
        CollaborationIdentityProvider provider,
        String target,
        Long jobId,
        Instant expiresAt,
        Long createdBy
    ) {
    }

    public record ProjectInvitation(
        Long id,
        Long projectId,
        Long targetUserId,
        String phoneHash,
        CollaborationIdentityProvider provider,
        String target,
        Long jobId,
        String status,
        Instant expiresAt,
        Long createdBy
    ) {
    }
}
