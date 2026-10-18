package com.zhuoyu.delivery.visualization.bimlw.automation;

import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ProjectBimLwQueueSummary;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.WorkerNodeStatus;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.WorkerNodeView;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BimLwV2AutomationDashboardRepository {

    private static final Duration OFFLINE_AFTER = Duration.ofMinutes(2);
    private final NamedParameterJdbcTemplate jdbc;

    public BimLwV2AutomationDashboardRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<WorkerNodeView> workers() {
        Instant now = Instant.now();
        return jdbc.query("""
            SELECT node.node_handle, node.display_name, node.node_kind,
                   node.status, node.max_concurrency, node.last_seen_at,
                   COUNT(binding.id) AS active_attempts,
                   CASE WHEN COUNT(binding.id) = 1
                        THEN MIN(binding.attempt_handle) ELSE NULL END
                       AS current_attempt_handle
            FROM visualization_bim_worker_nodes node
            LEFT JOIN visualization_bim_worker_attempt_bindings binding
              ON binding.node_id = node.id
             AND binding.state = 'ACTIVE'
             AND binding.lease_expires_at > CURRENT_TIMESTAMP(6)
            WHERE node.last_seen_at IS NOT NULL
            GROUP BY node.id, node.node_handle, node.display_name,
                     node.node_kind, node.status, node.max_concurrency,
                     node.last_seen_at
            ORDER BY node.display_name, node.id
            """, Map.of(), (row, ignored) -> {
                Timestamp heartbeat = row.getTimestamp("last_seen_at");
                Instant lastHeartbeat = heartbeat == null ? null : heartbeat.toInstant();
                int storedActive = row.getInt("active_attempts");
                WorkerNodeStatus status = status(
                    row.getString("status"), lastHeartbeat, now, storedActive
                );
                int active = status == WorkerNodeStatus.OFFLINE
                    ? 0 : storedActive;
                String currentAttempt = active == 1
                    ? row.getString("current_attempt_handle") : null;
                return new WorkerNodeView(
                    row.getString("node_handle"), row.getString("display_name"),
                    status, Set.of("IFC"), lastHeartbeat,
                    row.getInt("max_concurrency"), active, currentAttempt
                );
            });
    }

    public ProjectBimLwQueueSummary queue(long projectId) {
        return jdbc.queryForObject("""
            SELECT
              SUM(CASE WHEN priority_class = 'MANUAL_HIGH' THEN 1 ELSE 0 END)
                  AS manual_count,
              SUM(CASE WHEN priority_class = 'AUTO_NORMAL' THEN 1 ELSE 0 END)
                  AS auto_count,
              MIN(CASE WHEN priority_class = 'MANUAL_HIGH'
                       THEN first_queued_at END) AS next_manual,
              MIN(CASE WHEN priority_class = 'AUTO_NORMAL'
                       THEN first_queued_at END) AS next_auto
            FROM visualization_bim_lw_jobs
            WHERE project_id = :projectId AND status = 'PENDING'
            """, Map.of("projectId", projectId), (row, ignored) ->
            new ProjectBimLwQueueSummary(
                row.getLong("manual_count"), row.getLong("auto_count"),
                instant(row.getTimestamp("next_manual")),
                instant(row.getTimestamp("next_auto"))
            ));
    }

    private static WorkerNodeStatus status(
        String stored,
        Instant heartbeat,
        Instant now,
        int activeAttempts
    ) {
        if (heartbeat == null || Duration.between(heartbeat, now).compareTo(OFFLINE_AFTER) > 0
            || "REVOKED".equals(stored)) {
            return WorkerNodeStatus.OFFLINE;
        }
        if ("PAUSED".equals(stored)) {
            return activeAttempts > 0
                ? WorkerNodeStatus.DRAINING : WorkerNodeStatus.PAUSED;
        }
        return WorkerNodeStatus.ACTIVE;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
