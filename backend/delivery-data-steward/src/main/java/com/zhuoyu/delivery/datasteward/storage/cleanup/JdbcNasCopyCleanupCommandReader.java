package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQL-only durable receipts and server-owned work. No physical identity is an HTTP input. */
final class JdbcNasCopyCleanupCommandReader {
    private static final String INVALID = "NAS_COPY_RECEIPT_INVALID";
    private static final String WORK_INVALID = "NAS_COPY_ITEM_SNAPSHOT_CHANGED";
    private static final Set<String> PLAN_STATES = Set.of("DRAFT", "RUNNING", "PAUSING", "PAUSED",
        "COMPLETED", "COMPLETED_WITH_ISSUES");
    private static final Set<String> BASE_FIELDS = Set.of("planHandle", "planStatus", "rowVersion");
    private static final List<String> COUNTS = List.of("readyItems", "retainedItems", "absentItems",
        "uncertainItems", "failedItems");
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate existing;

    JdbcNasCopyCleanupCommandReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
        var manager = new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()));
        manager.setValidateExistingTransaction(true);
        existing = new TransactionTemplate(manager);
        existing.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        existing.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    Stored read(long projectId, long actorId, String planHandle, long commandId, String requestDigest) {
        return readSql(() -> {
            NasCopyCleanupPolicy.require(projectId > 0 && actorId > 0 && commandId > 0
                && planHandle != null && planHandle.matches("ncp_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                && digest(requestDigest), "NAS_COPY_COMMAND_NOT_FOUND");
            var rows = jdbc.queryForList("""
                SELECT command.id,command.operation,command.status,command.safe_receipt_json
                FROM data_nas_copy_cleanup_commands command
                JOIN data_nas_copy_cleanup_plans plan ON plan.plan_handle=command.plan_handle
                WHERE plan.project_id=:project AND plan.plan_handle=:plan
                  AND command.id=:command AND command.requested_by=:actor AND command.request_digest=:request
                """, new MapSqlParameterSource("project", projectId).addValue("plan", planHandle)
                .addValue("command", commandId).addValue("actor", actorId).addValue("request", requestDigest));
            NasCopyCleanupPolicy.require(rows.size() == 1, "NAS_COPY_COMMAND_NOT_FOUND");
            var row = rows.getFirst();
            var operation = JdbcNasCopyCleanupCommandLedger.Operation.valueOf((String) row.get("operation"));
            String state = (String) row.get("status");
            NasCopyCleanupPolicy.require(Set.of("RECEIVED", "RUNNING", "COMPLETED", "FAILED").contains(state), INVALID);
            Object raw = row.get("safe_receipt_json");
            NasCopyCleanupPolicy.require("COMPLETED".equals(state) == (raw != null), INVALID);
            SafeReceipt receipt = raw == null ? null : receipt(raw, operation, planHandle);
            return new Stored(commandId, operation, state, receipt);
        });
    }

    void requireProject(long project, String plan) {
        readSql(() -> {
            NasCopyCleanupPolicy.require(jdbc.queryForList("""
                SELECT plan_handle FROM data_nas_copy_cleanup_plans
                WHERE project_id=:project AND plan_handle=:plan
                """, new MapSqlParameterSource("project", project).addValue("plan", plan)).size() == 1,
                "NAS_COPY_PLAN_NOT_FOUND");
            return null;
        });
    }

    List<Work> select(long project, JdbcNasCopyCleanupCommandLedger.Lease command, Instant now) {
        return readSql(() -> {
            NasCopyCleanupPolicy.require(command != null && now != null && now.isBefore(command.expires())
                && command.limit() >= 1 && command.limit() <= 10, "NAS_COPY_COMMAND_LEASE_LOST");
            var rows = jdbc.queryForList("""
                SELECT item.*,file.id AS scoped_file,source.id AS scoped_source
                FROM data_nas_copy_cleanup_items item
                JOIN data_nas_copy_cleanup_plans plan ON plan.plan_handle=item.plan_handle
                LEFT JOIN data_file_resources file ON file.id=item.file_id AND file.project_id=plan.project_id
                LEFT JOIN data_file_source_bindings source ON source.id=item.source_binding_id
                  AND source.project_id=plan.project_id AND source.file_id=item.file_id
                WHERE plan.project_id=:project AND plan.plan_handle=:plan
                ORDER BY item.item_sequence LIMIT 101
                """, new MapSqlParameterSource("project", project).addValue("plan", command.plan()));
            NasCopyCleanupPolicy.require(!rows.isEmpty() && rows.size() <= 100, WORK_INVALID);
            boolean retry = command.operation() == JdbcNasCopyCleanupCommandLedger.Operation.RETRY;
            var result = new ArrayList<Work>();
            for (var row : rows) {
                String state = text(row, "status");
                NasCopyCleanupPolicy.require(java.util.Arrays.stream(NasCopyCleanupPolicy.ItemState.values())
                    .anyMatch(value -> value.name().equals(state)), WORK_INVALID);
                boolean intent = Set.of("DELETE_REQUESTED", "OUTCOME_UNKNOWN").contains(state);
                if (retry && "FAILED".equals(state))
                    throw NasCopyCleanupPolicy.rejected("NAS_COPY_RECOVERY_INTENT_REQUIRED");
                NasCopyCleanupPolicy.require(retry || !intent, "NAS_COPY_RECOVERY_REQUIRED");
                if (!(retry ? intent : "READY".equals(state))) continue;
                if (retry) {
                    NasCopyCleanupPolicy.require(digest((String) row.get("intent_digest"))
                        && row.get("lease_expires_at") instanceof Timestamp
                        && !now.isBefore(((Timestamp) row.get("lease_expires_at")).toInstant())
                        && number(row.get("lease_epoch")) < command.epoch(), "NAS_COPY_RECOVERY_INTENT_REQUIRED");
                }
                // Validate every eligible row, not only the first page, before any external work.
                var work = work(project, row);
                if (result.size() < command.limit()) result.add(work);
            }
            NasCopyCleanupPolicy.require(!retry || !result.isEmpty(), "NAS_COPY_RECOVERY_INTENT_REQUIRED");
            return List.copyOf(result);
        });
    }

    private static Work work(long project, Map<String, Object> row) {
        NasCopyCleanupPolicy.require(row.get("scoped_file") != null && row.get("scoped_source") != null, WORK_INVALID);
        var target = new NasCopyCleanupObjectPort.Target(number(row.get("storage_object_id")), text(row, "provider"),
            text(row, "bucket"), text(row, "object_key"), text(row, "physical_version"), text(row, "etag"),
            text(row, "checksum"), number(row.get("size_bytes")));
        String handle = text(row, "item_handle");
        long version = number(row.get("row_version")), file = number(row.get("file_id"));
        long binding = number(row.get("source_binding_id")), sourceVersion = number(row.get("source_row_version"));
        NasCopyCleanupPolicy.require(handle.matches("nci_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
            && version >= 1 && file > 0 && binding > 0 && sourceVersion >= 0
            && digest((String) row.get("snapshot_digest")) && digest((String) row.get("provider_digest"))
            && digest((String) row.get("source_uri_digest")) && digest((String) row.get("source_path_digest"))
            && target.keyDigest().equals(row.get("key_digest"))
            && target.physicalDigest().equals(row.get("physical_digest")), WORK_INVALID);
        return new Work(project, handle, version, file, binding, sourceVersion,
            number(row.get("source_mtime_millis")), target);
    }

    private static SafeReceipt receipt(Object raw, JdbcNasCopyCleanupCommandLedger.Operation operation, String plan) {
        try {
            NasCopyCleanupPolicy.require(raw instanceof String && ((String) raw).length() <= 4096, INVALID);
            JsonNode json = JSON.readTree((String) raw);
            NasCopyCleanupPolicy.require(json != null && json.isObject(), INVALID);
            var fields = new HashSet<String>();
            json.fieldNames().forEachRemaining(fields::add);
            var expected = new HashSet<>(BASE_FIELDS);
            if (operation != JdbcNasCopyCleanupCommandLedger.Operation.PAUSE) expected.addAll(COUNTS);
            NasCopyCleanupPolicy.require(fields.equals(expected) && json.get("planHandle").isTextual()
                && plan.equals(json.get("planHandle").textValue()) && json.get("planStatus").isTextual()
                && PLAN_STATES.contains(json.get("planStatus").textValue()), INVALID);
            long version = jsonNumber(json.get("rowVersion"));
            NasCopyCleanupPolicy.require(version >= 1, INVALID);
            if (operation == JdbcNasCopyCleanupCommandLedger.Operation.PAUSE) {
                NasCopyCleanupPolicy.require(Set.of("PAUSED", "PAUSING").contains(json.get("planStatus").textValue()), INVALID);
                return new SafeReceipt(plan, json.get("planStatus").textValue(), version, null, null, null, null, null);
            }
            var counts = COUNTS.stream().map(name -> jsonNumber(json.get(name))).toList();
            long total = 0;
            for (long count : counts) { NasCopyCleanupPolicy.require(count >= 0 && count <= 100, INVALID); total += count; }
            NasCopyCleanupPolicy.require(total >= 1 && total <= 100, INVALID);
            return new SafeReceipt(plan, json.get("planStatus").textValue(), version,
                counts.get(0), counts.get(1), counts.get(2), counts.get(3), counts.get(4));
        } catch (Exception damaged) { throw NasCopyCleanupPolicy.rejected(INVALID); }
    }

    private static long jsonNumber(JsonNode value) {
        NasCopyCleanupPolicy.require(value != null && value.isIntegralNumber() && value.canConvertToLong(), INVALID);
        return value.longValue();
    }

    private <T> T readSql(Supplier<T> action) {
        try {
            var source = jdbc.getJdbcTemplate().getDataSource();
            NasCopyCleanupPolicy.require(TransactionSynchronizationManager.isActualTransactionActive()
                && Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(
                    TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                && TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder
                && !holder.getConnection().getAutoCommit()
                && holder.getConnection().getTransactionIsolation() == java.sql.Connection.TRANSACTION_READ_COMMITTED,
                "NAS_COPY_COMMAND_TRANSACTION_REQUIRED");
            existing.executeWithoutResult(s -> { });
            return action.get();
        } catch (BusinessException rejected) { throw rejected; }
        catch (Exception unavailable) { throw NasCopyCleanupPolicy.rejected("NAS_COPY_COMMAND_READ_UNAVAILABLE"); }
    }

    private static String text(Map<String, Object> row, String field) {
        NasCopyCleanupPolicy.require(row.get(field) instanceof String, WORK_INVALID);
        return (String) row.get(field);
    }
    private static long number(Object value) {
        NasCopyCleanupPolicy.require(value instanceof Number, WORK_INVALID);
        try { return new BigDecimal(value.toString()).longValueExact(); }
        catch (RuntimeException invalid) { throw NasCopyCleanupPolicy.rejected(WORK_INVALID); }
    }
    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    record Stored(@JsonIgnore long commandId, JdbcNasCopyCleanupCommandLedger.Operation operation, String status,
        SafeReceipt receipt) { }

    record SafeReceipt(String planHandle, String planStatus, long rowVersion, Long readyItems,
        Long retainedItems, Long absentItems, Long uncertainItems, Long failedItems) { }

    record Work(long projectId, String itemHandle, long rowVersion, long fileId, long sourceBindingId,
        long sourceRowVersion, long sourceMtimeMillis, NasCopyCleanupObjectPort.Target target) {
        @JsonValue private Map<String, Object> redacted() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupWork[redacted]"; }
    }
}
