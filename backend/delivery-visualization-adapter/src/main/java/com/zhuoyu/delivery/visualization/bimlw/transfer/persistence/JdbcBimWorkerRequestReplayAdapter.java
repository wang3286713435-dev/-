package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerRequestReplayPort;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** MySQL-backed global replay fence shared by every remote-worker gateway. */
public final class JdbcBimWorkerRequestReplayAdapter
    implements BimWorkerRequestReplayPort {

    private final NamedParameterJdbcTemplate jdbc;
    private final Duration retention;

    public JdbcBimWorkerRequestReplayAdapter(
        NamedParameterJdbcTemplate jdbc,
        Duration retention
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.retention = Objects.requireNonNull(retention, "retention");
        if (retention.isNegative() || retention.isZero()
            || retention.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException(
                "replay retention must be between one nanosecond and 30 days"
            );
        }
    }

    @Override
    public boolean consume(Request request) {
        Request safe = Objects.requireNonNull(request, "request");
        Instant expiresAt = safe.receivedAt().plus(retention);
        int inserted = jdbc.update(
            """
            INSERT IGNORE INTO visualization_bim_worker_request_replays (
                node_id, request_id, operation, sent_at, received_at, expires_at
            )
            SELECT node.id, :requestId, :operation, :sentAt,
                   :receivedAt, :expiresAt
            FROM visualization_bim_worker_nodes node
            WHERE node.node_handle = :nodeHandle
              AND node.status = 'ACTIVE'
              AND node.revoked_at IS NULL
            """,
            Map.of(
                "nodeHandle", safe.nodeId(),
                "requestId", safe.requestId(),
                "operation", safe.operation().name(),
                "sentAt", safe.sentAt(),
                "receivedAt", safe.receivedAt(),
                "expiresAt", expiresAt
            )
        );
        return inserted == 1;
    }

    /** Bounded maintenance helper; request IDs remain unique until deleted. */
    public int purgeExpired(int limit) {
        if (limit < 1 || limit > 10_000) {
            throw new IllegalArgumentException(
                "replay purge limit must be between 1 and 10000"
            );
        }
        return jdbc.update(
            """
            DELETE FROM visualization_bim_worker_request_replays
            WHERE expires_at < UTC_TIMESTAMP(6)
            ORDER BY expires_at, id
            LIMIT :limit
            """,
            Map.of("limit", limit)
        );
    }
}
