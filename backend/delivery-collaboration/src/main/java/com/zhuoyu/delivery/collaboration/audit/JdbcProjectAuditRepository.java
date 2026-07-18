package com.zhuoyu.delivery.collaboration.audit;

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
                NULL,
                :detailsJson
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", event.projectId())
            .addValue("actorUserId", event.actorUserId())
            .addValue("actionCode", event.actionCode())
            .addValue("targetType", event.targetType())
            .addValue("targetId", String.valueOf(event.targetId()))
            .addValue("detailsJson", event.detailsJson()));
    }
}
