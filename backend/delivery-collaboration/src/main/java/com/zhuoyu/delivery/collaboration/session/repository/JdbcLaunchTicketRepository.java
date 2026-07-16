package com.zhuoyu.delivery.collaboration.session.repository;

import com.zhuoyu.delivery.collaboration.session.domain.LaunchTicket;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcLaunchTicketRepository {

    private static final RowMapper<LaunchTicket> ROW_MAPPER = JdbcLaunchTicketRepository::map;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcLaunchTicketRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long insert(LaunchTicket.New ticket) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_launch_tickets (
                token_hash, user_id, project_id, target, target_path, job_id,
                status, expires_at
            ) VALUES (
                :tokenHash, :userId, :projectId, :target, :targetPath, :jobId,
                'ISSUED', :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("tokenHash", ticket.tokenDigest().value())
            .addValue("userId", ticket.userId())
            .addValue("projectId", ticket.projectId())
            .addValue("target", ticket.target())
            .addValue("targetPath", ticket.targetPath())
            .addValue("jobId", ticket.jobId())
            .addValue("expiresAt", Timestamp.from(ticket.expiresAt())), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "launch ticket id").longValue();
    }

    /**
     * The conditional UPDATE is the serialization point: InnoDB locks the
     * matching row, so concurrent consumers cannot both change ISSUED to
     * CONSUMED. The following SELECT runs in the same transaction.
     */
    @Transactional
    public Optional<LaunchTicket> consume(TokenDigest tokenDigest, Instant now) {
        var parameters = new MapSqlParameterSource()
            .addValue("tokenHash", tokenDigest.value())
            .addValue("now", Timestamp.from(now));
        int updated = jdbcTemplate.update("""
            UPDATE collab_launch_tickets
            SET status = 'CONSUMED', consumed_at = :now
            WHERE token_hash = :tokenHash
              AND status = 'ISSUED'
              AND consumed_at IS NULL
              AND expires_at > :now
            """, parameters);
        if (updated != 1) {
            return Optional.empty();
        }
        List<LaunchTicket> rows = jdbcTemplate.query("""
            SELECT id, user_id, project_id, target, target_path, job_id,
                   expires_at, consumed_at
            FROM collab_launch_tickets
            WHERE token_hash = :tokenHash
              AND status = 'CONSUMED'
              AND consumed_at IS NOT NULL
            """, parameters, ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public boolean revoke(TokenDigest tokenDigest) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_launch_tickets
            SET status = 'REVOKED'
            WHERE token_hash = :tokenHash
              AND status = 'ISSUED'
            """, new MapSqlParameterSource("tokenHash", tokenDigest.value()));
        return updated == 1;
    }

    private static LaunchTicket map(ResultSet resultSet, int rowNum) throws SQLException {
        Timestamp consumedAt = resultSet.getTimestamp("consumed_at");
        return new LaunchTicket(
            resultSet.getLong("id"),
            resultSet.getLong("user_id"),
            resultSet.getLong("project_id"),
            resultSet.getString("target"),
            resultSet.getString("target_path"),
            (Long) resultSet.getObject("job_id"),
            resultSet.getTimestamp("expires_at").toInstant(),
            consumedAt == null ? null : consumedAt.toInstant()
        );
    }
}
