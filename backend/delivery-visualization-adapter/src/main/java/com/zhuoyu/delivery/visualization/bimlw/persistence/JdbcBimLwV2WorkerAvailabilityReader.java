package com.zhuoyu.delivery.visualization.bimlw.persistence;

import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcBimLwV2WorkerAvailabilityReader
    implements BimLwV2WorkerAvailabilityReader {

    private static final int HEARTBEAT_FRESHNESS_SECONDS = 30;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcBimLwV2WorkerAvailabilityReader(
        NamedParameterJdbcTemplate jdbc
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public boolean hasHealthyIfcWorker() {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_worker_nodes node
            JOIN visualization_bim_worker_node_certificates certificate
              ON certificate.node_id = node.id
             AND certificate.state = 'ACTIVE'
             AND certificate.valid_from <= UTC_TIMESTAMP(6)
             AND certificate.valid_until > UTC_TIMESTAMP(6)
            WHERE node.status = 'ACTIVE'
              AND node.node_kind = 'WINDOWS_ONE_STOP'
              AND node.last_seen_at IS NOT NULL
              AND node.last_seen_at >= TIMESTAMPADD(
                    SECOND, -:freshnessSeconds, UTC_TIMESTAMP(6)
                  )
            """, Map.of(
                "freshnessSeconds", HEARTBEAT_FRESHNESS_SECONDS
            ), Integer.class);
        return count != null && count > 0;
    }
}
