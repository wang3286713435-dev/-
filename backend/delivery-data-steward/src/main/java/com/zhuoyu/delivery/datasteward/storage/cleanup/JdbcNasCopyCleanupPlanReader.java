package com.zhuoyu.delivery.datasteward.storage.cleanup;

import java.time.Clock;
import java.time.Instant;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Historical metadata only. The application must independently reauthorize administrator/project access. */
final class JdbcNasCopyCleanupPlanReader {
    private static final long MAX_SEQUENCE = 4_294_967_295L;
    private static final String UUID_SHAPE = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final Set<String> PLAN_STATES = Set.of(
        "DRAFT", "RUNNING", "PAUSING", "PAUSED", "COMPLETED", "COMPLETED_WITH_ISSUES");
    // Fixed reasons currently emitted by the reference inspector, never arbitrary stored text.
    private static final Set<String> REASONS = Set.of(
        "NAS_COPY_INSPECTION_SCOPE_INVALID", "NAS_COPY_MIGRATION_PROVENANCE_UNPROVEN",
        "NAS_COPY_OTHER_CLEANUP_REFERENCE", "NAS_COPY_OWNER_ITEM_MISMATCH", "NAS_COPY_RAW_CATALOG_CHANGED",
        "NAS_COPY_RAW_LOCATOR_UNRESOLVED", "NAS_COPY_RAW_REFERENCE_PRESENT", "NAS_COPY_RAW_SCAN_CATALOG_CHANGED",
        "NAS_COPY_READ_COMMITTED_REQUIRED", "NAS_COPY_REFERENCES_CLEAR", "NAS_COPY_REFERENCE_CATALOG_CHANGED",
        "NAS_COPY_REFERENCE_INSPECTION_UNAVAILABLE", "NAS_COPY_REFERENCE_PRESENT", "NAS_COPY_REFERENCE_SCAN_INCOMPLETE",
        "NAS_COPY_SHARED_PHYSICAL_KEY", "NAS_COPY_SOURCE_PROOF_REJECTED", "NAS_COPY_SOURCE_PROOF_REQUIRED",
        "NAS_COPY_TARGET_CHANGED", "NAS_COPY_TRANSACTION_REQUIRED", "NAS_COPY_EXACT_VERSION_REQUIRED");
    private static final String INVALID_SCOPE = """
        CASE WHEN (item.file_id IS NOT NULL AND file.id IS NULL)
          OR (item.source_binding_id IS NOT NULL AND source.id IS NULL) THEN 1 ELSE 0 END
        """;
    private static final String SCOPED_ITEMS = """
        FROM data_nas_copy_cleanup_items item
        JOIN data_nas_copy_cleanup_plans plan ON plan.plan_handle=item.plan_handle
        LEFT JOIN data_file_resources file ON file.id=item.file_id AND file.project_id=plan.project_id
        LEFT JOIN data_file_source_bindings source ON source.id=item.source_binding_id
          AND source.project_id=plan.project_id AND source.file_id=item.file_id
        WHERE plan.project_id=:project AND plan.plan_handle=:plan
        """;

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final TransactionTemplate snapshot;

    JdbcNasCopyCleanupPlanReader(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.clock = Objects.requireNonNull(clock);
        var manager = new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()));
        this.snapshot = new TransactionTemplate(manager);
        this.snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshot.setReadOnly(true);
    }

    Summary summary(long expectedProjectId, String planHandle) {
        var parameters = scope(expectedProjectId, planHandle);
        return read(() -> {
            var plan = plan(parameters);
            var counts = counts(parameters);
            return new Summary(plan.handle, plan.status, plan.manifest, plan.version, plan.cutoff, plan.expires,
                !clock.instant().isBefore(plan.expires), plan.maxBytes, counts);
        });
    }

    List<Item> items(long expectedProjectId, String planHandle, Long afterSequence, int limit) {
        var parameters = scope(expectedProjectId, planHandle);
        NasCopyCleanupPolicy.require(limit >= 1 && limit <= 100
            && (afterSequence == null || afterSequence > 0 && afterSequence <= MAX_SEQUENCE), "NAS_COPY_PAGE_INVALID");
        long after = afterSequence == null ? 0 : afterSequence;
        parameters.addValue("after", after).addValue("limit", limit);
        return read(() -> {
            plan(parameters);
            // Reject unknown states or foreign bindings anywhere in the plan, including later pages.
            counts(parameters);
            var rows = jdbc.queryForList("""
                SELECT item.item_handle,item.item_sequence,item.status,item.reason_code,item.size_bytes,item.row_version,
                """ + INVALID_SCOPE + " AS invalid_scope " + SCOPED_ITEMS + """
                  AND item.item_sequence>:after ORDER BY item.item_sequence LIMIT :limit
                """, parameters);
            valid(rows.size() <= limit);
            var result = new java.util.ArrayList<Item>();
            long previous = after;
            for (var row : rows) {
                NasCopyCleanupPolicy.require(number(row.get("invalid_scope")) == 0, "NAS_COPY_PLAN_NOT_FOUND");
                String handle = text(row.get("item_handle"));
                valid(handle.matches("nci_" + UUID_SHAPE));
                long sequence = number(row.get("item_sequence"));
                valid(sequence > previous && sequence <= MAX_SEQUENCE);
                previous = sequence;
                String status = itemState(row.get("status"));
                String reason = row.get("reason_code") == null ? null : text(row.get("reason_code"));
                valid(reason == null || reason.matches("NAS_COPY_[A-Z_]{1,71}") && REASONS.contains(reason));
                Long size = row.get("size_bytes") == null ? null : number(row.get("size_bytes"));
                valid(size == null || size >= 0);
                long version = number(row.get("row_version"));
                valid(version >= 1);
                result.add(new Item(handle, sequence, status, reason, size, version));
            }
            return List.copyOf(result);
        });
    }

    private Plan plan(MapSqlParameterSource parameters) {
        var rows = jdbc.queryForList("""
            SELECT plan.plan_handle,plan.status,plan.manifest_digest,plan.row_version,
              plan.cutoff_at,plan.expires_at,plan.max_delete_bytes
            FROM data_nas_copy_cleanup_plans plan
            WHERE plan.project_id=:project AND plan.plan_handle=:plan
            """, parameters);
        NasCopyCleanupPolicy.require(rows.size() == 1, "NAS_COPY_PLAN_NOT_FOUND");
        var row = rows.getFirst();
        String handle = text(row.get("plan_handle"));
        valid(handle.equals(parameters.getValue("plan")) && handle.matches("ncp_" + UUID_SHAPE));
        String status = text(row.get("status"));
        NasCopyCleanupPolicy.require(PLAN_STATES.contains(status), "NAS_COPY_PLAN_STATE_INVALID");
        String manifest = text(row.get("manifest_digest"));
        valid(manifest.matches("[0-9a-f]{64}"));
        long version = number(row.get("row_version"));
        long maxBytes = number(row.get("max_delete_bytes"));
        Instant cutoff = instant(row.get("cutoff_at"));
        Instant expires = instant(row.get("expires_at"));
        valid(version >= 1 && maxBytes > 0 && !cutoff.isAfter(clock.instant()) && expires.isAfter(cutoff));
        return new Plan(handle, status, manifest, version, cutoff, expires, maxBytes);
    }

    private Map<String, Long> counts(MapSqlParameterSource parameters) {
        var counts = new LinkedHashMap<String, Long>();
        for (var state : NasCopyCleanupPolicy.ItemState.values()) counts.put(state.name(), 0L);
        for (var row : jdbc.queryForList("SELECT item.status,COUNT(*) AS item_count,"
                + "MIN(item.item_sequence) AS min_sequence,MAX(item.item_sequence) AS max_sequence,SUM("
                + INVALID_SCOPE + ") AS invalid_scope " + SCOPED_ITEMS + " GROUP BY item.status", parameters)) {
            NasCopyCleanupPolicy.require(number(row.get("invalid_scope")) == 0, "NAS_COPY_PLAN_NOT_FOUND");
            String status = itemState(row.get("status"));
            long count = number(row.get("item_count"));
            valid(count > 0 && counts.get(status) == 0
                && number(row.get("min_sequence")) >= 1 && number(row.get("max_sequence")) <= MAX_SEQUENCE);
            counts.put(status, count);
        }
        return Map.copyOf(counts);
    }

    private <T> T read(Supplier<T> operation) {
        try {
            return snapshot.execute(status -> operation.get());
        } catch (BusinessException rejected) {
            throw rejected;
        } catch (RuntimeException unavailable) {
            // A database exception may include SQL, bound values or damaged stored text.
            throw NasCopyCleanupPolicy.rejected("NAS_COPY_PLAN_READ_UNAVAILABLE");
        }
    }

    private static MapSqlParameterSource scope(long project, String plan) {
        NasCopyCleanupPolicy.require(project > 0 && plan != null && plan.matches("ncp_" + UUID_SHAPE),
            "NAS_COPY_PLAN_NOT_FOUND");
        return new MapSqlParameterSource("project", project).addValue("plan", plan);
    }

    private static String itemState(Object value) {
        NasCopyCleanupPolicy.require(value instanceof String && java.util.Arrays.stream(NasCopyCleanupPolicy.ItemState.values())
            .anyMatch(state -> state.name().equals(value)), "NAS_COPY_ITEM_STATE_INVALID");
        return (String) value;
    }

    private static String text(Object value) {
        valid(value instanceof String);
        return (String) value;
    }

    private static long number(Object value) {
        valid(value instanceof Number);
        try { return new BigDecimal(value.toString()).longValueExact(); }
        catch (NumberFormatException | ArithmeticException invalid) {
            throw NasCopyCleanupPolicy.rejected("NAS_COPY_PLAN_READ_INVALID");
        }
    }

    private static Instant instant(Object value) {
        valid(value instanceof Timestamp);
        return ((Timestamp) value).toInstant();
    }

    private static void valid(boolean value) {
        NasCopyCleanupPolicy.require(value, "NAS_COPY_PLAN_READ_INVALID");
    }

    private record Plan(String handle, String status, String manifest, long version, Instant cutoff,
        Instant expires, long maxBytes) { }

    record Summary(String planHandle, String status, String manifestDigest, long rowVersion,
        Instant cutoffAt, Instant expiresAt, boolean expired, long maxDeleteBytes,
        Map<String, Long> itemCounts) { }

    record Item(String itemHandle, long sequence, String status, String reasonCode,
        Long sizeBytes, long rowVersion) { }
}
