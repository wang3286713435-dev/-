package com.zhuoyu.delivery.datasteward.change;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectChangeRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ProjectChangeRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long latestEventId(Long projectId) {
        Long value = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(id), 0)
            FROM data_asset_events
            WHERE project_id = :projectId
            """, new MapSqlParameterSource("projectId", projectId), Long.class);
        return value == null ? 0L : value;
    }

    public List<RawProjectEvent> findAfter(
        Long projectId,
        long afterEventId,
        int limit
    ) {
        return jdbcTemplate.query("""
            SELECT id, project_id, event_type, aggregate_type, aggregate_id,
                   action_code, created_at
            FROM data_asset_events
            WHERE project_id = :projectId
              AND id > :afterEventId
            ORDER BY id ASC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("afterEventId", afterEventId)
            .addValue("limit", Math.max(1, Math.min(limit, 201))), (
                resultSet,
                rowNum
            ) -> {
                Timestamp createdAt = resultSet.getTimestamp("created_at");
                return new RawProjectEvent(
                    resultSet.getLong("id"),
                    resultSet.getLong("project_id"),
                    resultSet.getString("event_type"),
                    resultSet.getString("aggregate_type"),
                    resultSet.getString("aggregate_id"),
                    resultSet.getString("action_code"),
                    createdAt == null ? null : createdAt.toInstant()
                );
            });
    }

    public record RawProjectEvent(
        long id,
        Long projectId,
        String eventType,
        String aggregateType,
        String aggregateId,
        String actionCode,
        Instant occurredAt
    ) {
    }
}
