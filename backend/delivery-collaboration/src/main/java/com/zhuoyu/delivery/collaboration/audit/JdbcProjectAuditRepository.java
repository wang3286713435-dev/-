package com.zhuoyu.delivery.collaboration.audit;

import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcProjectAuditRepository implements ProjectAuditRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcProjectAuditRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void append(ProjectAuditEvent event) {
        jdbcTemplate.update("""
            INSERT INTO collab_audit_logs (
                project_id,
                actor_user_id,
                action_code,
                target_type,
                target_id,
                trace_id,
                details_json
            ) VALUES (
                :projectId,
                :actorUserId,
                :actionCode,
                :targetType,
                :targetId,
                :traceId,
                :detailsJson
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", event.projectId())
            .addValue("actorUserId", event.actorUserId())
            .addValue("actionCode", event.actionCode())
            .addValue("targetType", event.targetType())
            .addValue("targetId", event.targetId())
            .addValue("traceId", event.traceId())
            .addValue("detailsJson", event.detailsJson()));
    }

    @Override
    public List<ProjectAuditRow> listBefore(Long projectId, long beforeId, int limit) {
        return jdbcTemplate.query("""
            SELECT id,
                   project_id,
                   actor_user_id,
                   action_code,
                   target_type,
                   target_id,
                   trace_id,
                   details_json,
                   created_at
            FROM collab_audit_logs
            WHERE project_id = :projectId
              AND id < :beforeId
            ORDER BY id DESC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("beforeId", beforeId)
            .addValue("limit", limit),
            (resultSet, rowNumber) -> new ProjectAuditRow(
                resultSet.getLong("id"),
                resultSet.getLong("project_id"),
                resultSet.getObject("actor_user_id", Long.class),
                resultSet.getString("action_code"),
                resultSet.getString("target_type"),
                resultSet.getString("target_id"),
                resultSet.getString("trace_id"),
                resultSet.getString("details_json"),
                resultSet.getTimestamp("created_at").toInstant()
            ));
    }
}
