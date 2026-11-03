package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQL-only admission. The application composes authorization and audit in this same transaction. */
final class JdbcNasCopyCleanupCommandLedger {
    enum Operation { EXECUTE, PAUSE, RETRY }

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final TransactionTemplate existingTransaction;

    JdbcNasCopyCleanupCommandLedger(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.clock = Objects.requireNonNull(clock);
        var manager = new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()));
        manager.setValidateExistingTransaction(true);
        this.existingTransaction = new TransactionTemplate(manager);
        this.existingTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        this.existingTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    Admission begin(String plan, long actor, String idempotency, String request, String manifest,
        long expectedVersion, Operation operation, int limit) {
        requireTransaction();
        NasCopyCleanupPolicy.require(plan != null && plan.matches("ncp_[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
            && actor > 0 && digest(idempotency) && digest(request) && digest(manifest)
            && expectedVersion >= 0 && operation != null
            && (operation == Operation.PAUSE ? limit == 0 : limit >= 1 && limit <= 10), "NAS_COPY_COMMAND_INVALID");
        var parameters = new MapSqlParameterSource("plan", plan).addValue("actor", actor)
            .addValue("idempotency", idempotency).addValue("request", request)
            .addValue("operation", operation.name());
        var plans = jdbc.queryForList("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=:plan FOR UPDATE", parameters);
        NasCopyCleanupPolicy.require(plans.size() == 1, "NAS_COPY_PLAN_NOT_FOUND");
        NasCopyCleanupPolicy.require(manifest.equals(plans.getFirst().get("manifest_digest")),
            "NAS_COPY_MANIFEST_CHANGED");
        var existing = jdbc.queryForList("""
            SELECT id,request_digest,operation FROM data_nas_copy_cleanup_commands
            WHERE plan_handle=:plan AND requested_by=:actor AND idempotency_digest=:idempotency
            """, parameters);
        if (!existing.isEmpty()) {
            var command = existing.getFirst();
            NasCopyCleanupPolicy.require(request.equals(command.get("request_digest"))
                && operation.name().equals(command.get("operation")), "NAS_COPY_IDEMPOTENCY_CONFLICT");
            return new Admission(((Number) command.get("id")).longValue(), true, null);
        }
        NasCopyCleanupPolicy.require(((Number) plans.getFirst().get("row_version")).longValue() == expectedVersion,
            "NAS_COPY_PLAN_CHANGED");
        String planState = (String) plans.getFirst().get("status");
        Object oldOwner = plans.getFirst().get("execution_command_id");
        NasCopyCleanupPolicy.require(switch (operation) {
            case EXECUTE -> "DRAFT".equals(planState) || "PAUSED".equals(planState)
                || oldOwner != null && ("RUNNING".equals(planState) || "PAUSING".equals(planState));
            case PAUSE, RETRY -> java.util.Set.of("DRAFT", "RUNNING", "PAUSING", "PAUSED", "COMPLETED_WITH_ISSUES")
                .contains(planState);
        }, "NAS_COPY_PLAN_STATE_INVALID");
        NasCopyCleanupPolicy.require(operation != Operation.EXECUTE
            || now().isBefore(((Timestamp) plans.getFirst().get("expires_at")).toInstant()),
            "NAS_COPY_PLAN_EXPIRED");
        if (operation == Operation.PAUSE) {
            String next = oldOwner == null ? "PAUSED" : "PAUSING";
            String receipt = encode(Map.of("planHandle", plan, "planStatus", next,
                "rowVersion", ((Number) plans.getFirst().get("row_version")).longValue() + 1));
            var keys = new GeneratedKeyHolder();
            jdbc.update("""
                INSERT INTO data_nas_copy_cleanup_commands(plan_handle,requested_by,idempotency_digest,
                  request_digest,operation,status,safe_receipt_json,created_at,completed_at)
                VALUES (:plan,:actor,:idempotency,:request,:operation,'COMPLETED',:receipt,:now,:now)
                """, parameters.addValue("receipt", receipt).addValue("now", Timestamp.from(now())), keys, new String[] {"id"});
            jdbc.update("""
                UPDATE data_nas_copy_cleanup_plans SET status=CASE WHEN execution_command_id IS NULL
                  THEN 'PAUSED' ELSE 'PAUSING' END,row_version=row_version+1 WHERE plan_handle=:plan
                """, parameters);
            return new Admission(Objects.requireNonNull(keys.getKey()).longValue(), false, null);
        }
        if (oldOwner != null) {
            NasCopyCleanupPolicy.require(!now().isBefore(
                ((Timestamp) plans.getFirst().get("execution_lease_expires_at")).toInstant()), "NAS_COPY_COMMAND_BUSY");
            NasCopyCleanupPolicy.require(operation == Operation.RETRY, "NAS_COPY_RECOVERY_REQUIRED");
            int retired = jdbc.update("""
                UPDATE data_nas_copy_cleanup_commands SET status='FAILED',completed_at=:now
                WHERE id=:oldOwner AND plan_handle=:plan AND status='RUNNING'
                """, parameters.addValue("oldOwner", ((Number) oldOwner).longValue())
                .addValue("now", Timestamp.from(now())));
            NasCopyCleanupPolicy.require(retired == 1, "NAS_COPY_COMMAND_LEASE_LOST");
        }
        var keys = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_commands(plan_handle,requested_by,idempotency_digest,
              request_digest,operation,status,created_at)
            VALUES (:plan,:actor,:idempotency,:request,:operation,'RUNNING',:now)
            """, parameters.addValue("now", Timestamp.from(now())), keys, new String[] {"id"});
        long commandId = Objects.requireNonNull(keys.getKey()).longValue();
        long epoch = ((Number) plans.getFirst().get("execution_epoch")).longValue() + 1;
        String token = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        Instant expires = now().plusSeconds(300);
        jdbc.update("""
            UPDATE data_nas_copy_cleanup_plans SET status='RUNNING',row_version=row_version+1,
              execution_command_id=:command,execution_epoch=:epoch,execution_token_digest=:token,
              execution_lease_expires_at=:expires WHERE plan_handle=:plan
            """, parameters.addValue("command", commandId).addValue("epoch", epoch)
            .addValue("token", token).addValue("expires", Timestamp.from(expires)));
        return new Admission(commandId, false, new Lease(plan, commandId, actor, epoch, token, expires, operation, limit));
    }

    void requireOwned(Lease lease) {
        requireTransaction();
        requireFreshLease(lease);
        var rows = jdbc.queryForList("""
            SELECT plan.status FROM data_nas_copy_cleanup_plans plan
            JOIN data_nas_copy_cleanup_commands command ON command.id=plan.execution_command_id
              AND command.plan_handle=plan.plan_handle
            WHERE plan.plan_handle=:plan AND plan.execution_command_id=:command
              AND plan.execution_epoch=:epoch AND plan.execution_token_digest=:token
              AND plan.execution_lease_expires_at=:expires AND plan.execution_lease_expires_at>:now
              AND command.requested_by=:actor AND command.operation=:operation AND command.status='RUNNING'
              AND plan.status IN ('RUNNING','PAUSING') FOR UPDATE
            """, leaseParameters(lease).addValue("now", Timestamp.from(now())));
        NasCopyCleanupPolicy.require(rows.size() == 1, "NAS_COPY_COMMAND_LEASE_LOST");
        // The locking read may have waited past the timestamp bound before it started.
        requireFreshLease(lease);
    }

    void requireClaimable(Lease lease) {
        requireOwned(lease);
        var state = jdbc.queryForMap("SELECT status,expires_at FROM data_nas_copy_cleanup_plans WHERE plan_handle=:plan",
            leaseParameters(lease));
        requireFreshLease(lease);
        NasCopyCleanupPolicy.require("RUNNING".equals(state.get("status")), "NAS_COPY_PLAN_PAUSED");
        NasCopyCleanupPolicy.require(lease.operation != Operation.EXECUTE
            || now().isBefore(((Timestamp) state.get("expires_at")).toInstant()), "NAS_COPY_PLAN_EXPIRED");
    }

    void requireDeleteAllowed(Lease lease) {
        requireClaimable(lease);
        var expires = jdbc.queryForObject("SELECT expires_at FROM data_nas_copy_cleanup_plans WHERE plan_handle=:plan",
            leaseParameters(lease), Timestamp.class);
        requireFreshLease(lease);
        NasCopyCleanupPolicy.require(expires != null && now().isBefore(expires.toInstant()), "NAS_COPY_PLAN_EXPIRED");
    }

    Receipt finish(Lease lease) {
        requireOwned(lease);
        var plan = jdbc.queryForMap("SELECT status,row_version FROM data_nas_copy_cleanup_plans WHERE plan_handle=:plan",
            leaseParameters(lease));
        var counts = new java.util.HashMap<String, Long>();
        for (var row : jdbc.queryForList("""
            SELECT status,COUNT(*) AS item_count FROM data_nas_copy_cleanup_items
            WHERE plan_handle=:plan GROUP BY status
            """, leaseParameters(lease))) {
            counts.put((String) row.get("status"), ((Number) row.get("item_count")).longValue());
        }
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        NasCopyCleanupPolicy.require(total >= 1 && total <= 100 && counts.keySet().stream().allMatch(value ->
            java.util.Arrays.stream(NasCopyCleanupPolicy.ItemState.values()).anyMatch(state -> state.name().equals(value))),
            "NAS_COPY_ITEM_STATE_INVALID");
        long ready = counts.getOrDefault("READY", 0L);
        long retained = counts.getOrDefault("RETAINED", 0L);
        long absent = counts.getOrDefault("ABSENT_CONFIRMED", 0L);
        long uncertain = counts.getOrDefault("DELETE_REQUESTED", 0L) + counts.getOrDefault("OUTCOME_UNKNOWN", 0L);
        long failed = counts.getOrDefault("FAILED", 0L);
        String next = "PAUSING".equals(plan.get("status")) ? "PAUSED" : ready > 0 ? "DRAFT"
            : retained + uncertain + failed > 0 ? "COMPLETED_WITH_ISSUES" : "COMPLETED";
        var receipt = new Receipt(lease.plan, next, ((Number) plan.get("row_version")).longValue() + 1,
            ready, retained, absent, uncertain, failed);
        requireFreshLease(lease);
        var parameters = leaseParameters(lease).addValue("next", next).addValue("receipt", encode(receipt))
            .addValue("now", Timestamp.from(now()));
        try {
            NasCopyCleanupPolicy.require(jdbc.update("""
                UPDATE data_nas_copy_cleanup_commands SET status='COMPLETED',safe_receipt_json=:receipt,completed_at=:now
                WHERE id=:command AND plan_handle=:plan AND requested_by=:actor AND operation=:operation AND status='RUNNING'
                  AND EXISTS (SELECT 1 FROM data_nas_copy_cleanup_plans plan
                    WHERE plan.plan_handle=:plan AND plan.execution_command_id=:command AND plan.execution_epoch=:epoch
                      AND plan.execution_token_digest=:token AND plan.execution_lease_expires_at=:expires
                      AND plan.execution_lease_expires_at>:now AND plan.status IN ('RUNNING','PAUSING'))
                """, parameters) == 1, "NAS_COPY_COMMAND_LEASE_LOST");
            requireFreshLease(lease);
            // Refresh the second CAS deadline; both writes remain in the caller's transaction.
            parameters.addValue("now", Timestamp.from(now()));
            NasCopyCleanupPolicy.require(jdbc.update("""
                UPDATE data_nas_copy_cleanup_plans SET status=:next,row_version=row_version+1,
                  execution_command_id=NULL,execution_token_digest=NULL,execution_lease_expires_at=NULL
                WHERE plan_handle=:plan AND execution_command_id=:command AND execution_epoch=:epoch
                  AND execution_token_digest=:token AND execution_lease_expires_at=:expires
                  AND execution_lease_expires_at>:now AND status IN ('RUNNING','PAUSING')
                """, parameters) == 1, "NAS_COPY_COMMAND_LEASE_LOST");
            requireFreshLease(lease);
            return receipt;
        } catch (RuntimeException rejected) {
            // A caller catching a late rejection must not commit a partially written completion.
            existingTransaction.executeWithoutResult(status -> status.setRollbackOnly());
            throw rejected;
        }
    }

    private static MapSqlParameterSource leaseParameters(Lease lease) {
        return new MapSqlParameterSource("plan", lease.plan).addValue("command", lease.commandId)
            .addValue("epoch", lease.epoch).addValue("token", lease.token)
            .addValue("expires", Timestamp.from(lease.expires)).addValue("actor", lease.actor)
            .addValue("operation", lease.operation.name());
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private void requireFreshLease(Lease lease) {
        NasCopyCleanupPolicy.require(lease != null && now().isBefore(lease.expires), "NAS_COPY_COMMAND_LEASE_LOST");
    }

    private static String encode(Object receipt) {
        try { return new ObjectMapper().writeValueAsString(receipt); }
        catch (Exception rejected) { throw NasCopyCleanupPolicy.rejected("NAS_COPY_RECEIPT_INVALID"); }
    }

    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    private void requireTransaction() {
        NasCopyCleanupPolicy.require(TransactionSynchronizationManager.isActualTransactionActive()
            && Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                TransactionDefinition.ISOLATION_READ_COMMITTED), "NAS_COPY_COMMAND_TRANSACTION_REQUIRED");
        var source = jdbc.getJdbcTemplate().getDataSource();
        NasCopyCleanupPolicy.require(source != null && TransactionSynchronizationManager.hasResource(source),
            "NAS_COPY_COMMAND_TRANSACTION_REQUIRED");
        Boolean transactional;
        try {
            // Empty participation probe only: business failures must not mark the caller rollback-only here.
            existingTransaction.executeWithoutResult(status -> { });
            transactional = jdbc.getJdbcTemplate().execute((ConnectionCallback<Boolean>) connection ->
                DataSourceUtils.isConnectionTransactional(DataSourceUtils.getTargetConnection(connection), source)
                    && !connection.getAutoCommit() && connection.getTransactionIsolation() == Connection.TRANSACTION_READ_COMMITTED);
        } catch (RuntimeException unavailable) {
            throw NasCopyCleanupPolicy.rejected("NAS_COPY_COMMAND_TRANSACTION_REQUIRED");
        }
        NasCopyCleanupPolicy.require(Boolean.TRUE.equals(transactional), "NAS_COPY_COMMAND_TRANSACTION_REQUIRED");
    }

    record Admission(long commandId, boolean replayed, Lease lease) { }
    record Receipt(String planHandle, String planStatus, long rowVersion, long readyItems,
        long retainedItems, long absentItems, long uncertainItems, long failedItems) { }

    static final class Lease {
        private final String plan;
        private final long commandId;
        private final long actor;
        private final long epoch;
        private final String token;
        private final Instant expires;
        private final Operation operation;
        private final int limit;

        private Lease(String plan, long commandId, long actor, long epoch, String token, Instant expires,
            Operation operation, int limit) {
            this.plan = plan;
            this.commandId = commandId;
            this.actor = actor;
            this.epoch = epoch;
            this.token = token;
            this.expires = expires;
            this.operation = operation;
            this.limit = limit;
        }

        String plan() { return plan; }
        long commandId() { return commandId; }
        long actor() { return actor; }
        long epoch() { return epoch; }
        String token() { return token; }
        Instant expires() { return expires; }
        Operation operation() { return operation; }
        int limit() { return limit; }

        @JsonValue private Map<String, Object> redactedJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupCommandLease[redacted]"; }
    }
}
