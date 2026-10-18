package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BimWorkerNodeActivationMaintenanceRepository {

    public static final String ACTION = "bim-lw-v2.worker-node.activated";
    public static final String MODULE = "visualization-adapter";

    private final NamedParameterJdbcTemplate jdbc;

    public BimWorkerNodeActivationMaintenanceRepository(
        NamedParameterJdbcTemplate jdbc
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public ActivationResult activate(ActivationCommand command, Instant now) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(now, "now");
        MapSqlParameterSource parameters = command.parameters()
            .addValue("now", now)
            .addValue("reason", BimWorkerNodeActivationMaintenancePolicy.REASON);

        LockedNode node = lockNode(parameters);
        ExistingAudit replay = findAudit(command.idempotencyKey());
        if (replay != null) {
            replay.requireExact(command);
            requireReplayState(node, command);
            return new ActivationResult(
                node.nodeId(), node.nodeHandle(), false, "ACTIVE",
                node.rowVersion(), 1
            );
        }

        List<Long> certificates = lockValidActiveCertificates(parameters);
        List<Long> bindings = lockActiveBindings(parameters);
        BimWorkerNodeActivationMaintenancePolicy.decide(new
            BimWorkerNodeActivationMaintenancePolicy.Snapshot(
                command.nodeId(), command.nodeHandle(), command.rowVersion(),
                command.expectedMaxConcurrency(), node.nodeId(),
                node.nodeHandle(), node.status(), node.nodeKind(), node.rowVersion(),
                node.maxConcurrency(), certificates.size(), bindings.size()
            ));

        int changed = jdbc.update("""
            UPDATE visualization_bim_worker_nodes node
            SET node.status = 'ACTIVE',
                node.row_version = node.row_version + 1
            WHERE node.id = :nodeId
              AND node.node_handle = :nodeHandle
              AND node.status = 'PAUSED'
              AND node.row_version = :rowVersion
              AND node.max_concurrency = :expectedMaxConcurrency
              AND 1 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_worker_node_certificates certificate
                  WHERE certificate.node_id = node.id
                    AND certificate.state = 'ACTIVE'
                    AND certificate.valid_from <= :now
                    AND certificate.valid_until > :now
              )
              AND 0 = (
                  SELECT COUNT(*)
                  FROM visualization_bim_worker_attempt_bindings binding
                  WHERE binding.node_id = node.id
                    AND binding.state = 'ACTIVE'
              )
            """, parameters);
        if (changed != 1) {
            throw new IllegalStateException(
                "BIM worker node activation maintenance lost its locked evidence"
            );
        }
        return new ActivationResult(
            command.nodeId(), command.nodeHandle(), true, "ACTIVE",
            command.rowVersion() + 1, certificates.size()
        );
    }

    private LockedNode lockNode(MapSqlParameterSource parameters) {
        try {
            return jdbc.queryForObject("""
                SELECT id, node_handle, status, node_kind, row_version,
                       max_concurrency
                FROM visualization_bim_worker_nodes
                WHERE id = :nodeId AND node_handle = :nodeHandle
                FOR UPDATE
                """, parameters, (row, ignored) -> new LockedNode(
                    row.getLong("id"), row.getString("node_handle"),
                    row.getString("status"), row.getString("node_kind"),
                    row.getLong("row_version"),
                    row.getInt("max_concurrency")
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException(
                "BIM worker node activation maintenance rejected: exact node does not exist",
                exception
            );
        }
    }

    private List<Long> lockValidActiveCertificates(
        MapSqlParameterSource parameters
    ) {
        return jdbc.queryForList("""
            SELECT id
            FROM visualization_bim_worker_node_certificates
            WHERE node_id = :nodeId
              AND state = 'ACTIVE'
              AND valid_from <= :now
              AND valid_until > :now
            FOR UPDATE
            """, parameters, Long.class);
    }

    private List<Long> lockActiveBindings(MapSqlParameterSource parameters) {
        return jdbc.queryForList("""
            SELECT id
            FROM visualization_bim_worker_attempt_bindings
            WHERE node_id = :nodeId AND state = 'ACTIVE'
            FOR UPDATE
            """, parameters, Long.class);
    }

    private ExistingAudit findAudit(String idempotencyKey) {
        List<ExistingAudit> rows = jdbc.query("""
            SELECT target_id,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.nodeId'))
                       AS UNSIGNED) AS node_id,
                   JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.nodeHandle'))
                       AS node_handle,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(
                       details_json, '$.expectedRowVersion')) AS UNSIGNED)
                       AS expected_row_version,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(
                       details_json, '$.maxConcurrency')) AS UNSIGNED)
                       AS max_concurrency,
                   JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.reason'))
                       AS reason
            FROM core_audit_logs
            WHERE module_code = :module
              AND action_code = :action
              AND JSON_UNQUOTE(JSON_EXTRACT(
                  details_json, '$.idempotencyKey')) = :idempotencyKey
            FOR UPDATE
            """, new MapSqlParameterSource()
                .addValue("module", MODULE)
                .addValue("action", ACTION)
                .addValue("idempotencyKey", idempotencyKey),
            (row, ignored) -> new ExistingAudit(
                row.getString("target_id"), row.getLong("node_id"),
                row.getString("node_handle"),
                row.getLong("expected_row_version"),
                row.getInt("max_concurrency"), row.getString("reason")
            ));
        if (rows.size() > 1) {
            throw new IllegalStateException(
                "BIM worker node activation maintenance audit is not unique"
            );
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static void requireReplayState(
        LockedNode node,
        ActivationCommand command
    ) {
        if (!"ACTIVE".equals(node.status())
            || node.maxConcurrency() != command.expectedMaxConcurrency()
            || node.rowVersion() < command.rowVersion() + 1) {
            throw new IllegalStateException(
                "BIM worker node activation maintenance idempotent replay state mismatch"
            );
        }
    }

    public record ActivationCommand(
        long nodeId,
        String nodeHandle,
        long rowVersion,
        int expectedMaxConcurrency,
        String idempotencyKey
    ) {
        public ActivationCommand {
            if (nodeId <= 0 || rowVersion < 0 || expectedMaxConcurrency != 1) {
                throw new IllegalArgumentException(
                    "An exact single-concurrency worker node fence is required"
                );
            }
            if (nodeHandle == null
                || !nodeHandle.matches("bimnode_[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "An opaque worker node handle is required"
                );
            }
            if (idempotencyKey == null
                || !idempotencyKey.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                    "A SHA-256 idempotency key is required"
                );
            }
        }

        MapSqlParameterSource parameters() {
            return new MapSqlParameterSource()
                .addValue("nodeId", nodeId)
                .addValue("nodeHandle", nodeHandle)
                .addValue("rowVersion", rowVersion)
                .addValue("expectedMaxConcurrency", expectedMaxConcurrency)
                .addValue("idempotencyKey", idempotencyKey);
        }
    }

    public record ActivationResult(
        long nodeId,
        String nodeHandle,
        boolean changed,
        String status,
        long rowVersion,
        int activeCertificateCount
    ) {
    }

    private record LockedNode(
        long nodeId,
        String nodeHandle,
        String status,
        String nodeKind,
        long rowVersion,
        int maxConcurrency
    ) {
    }

    private record ExistingAudit(
        String targetId,
        long nodeId,
        String nodeHandle,
        long expectedRowVersion,
        int maxConcurrency,
        String reason
    ) {
        void requireExact(ActivationCommand command) {
            if (!String.valueOf(command.nodeId()).equals(targetId)
                || nodeId != command.nodeId()
                || !command.nodeHandle().equals(nodeHandle)
                || expectedRowVersion != command.rowVersion()
                || maxConcurrency != command.expectedMaxConcurrency()
                || !BimWorkerNodeActivationMaintenancePolicy.REASON.equals(reason)) {
                throw new IllegalStateException(
                    "BIM worker node activation maintenance idempotency scope mismatch"
                );
            }
        }
    }
}
