package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.annotation.JsonValue;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQL-only batch ownership gate. No partial batch escapes before every object's scope is established. */
final class JdbcNasCopyCleanupPreparationReader {
    private static final String SCOPE = "NAS_COPY_PLAN_SCOPE_INVALID";
    private static final String INVALID = "NAS_COPY_PLAN_CREATE_INVALID";
    private static final String CHANGED = "NAS_COPY_PLAN_SNAPSHOT_CHANGED";
    private final NamedParameterJdbcTemplate jdbc;
    private final DataSource source;
    private final TransactionTemplate read;

    JdbcNasCopyCleanupPreparationReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
        source = Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource());
        var manager = new DataSourceTransactionManager(source);
        manager.setValidateExistingTransaction(true);
        read = new TransactionTemplate(manager);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        read.setReadOnly(true);
    }

    OwnedBatch readOwned(long project, List<Long> ids) {
        outsideSql();
        NasCopyCleanupPolicy.require(project > 0 && ids != null && !ids.isEmpty() && ids.size() <= 100
            && ids.stream().allMatch(id -> id != null && id > 0) && new HashSet<>(ids).size() == ids.size(), INVALID);
        var requested = List.copyOf(ids);
        try {
            return read.execute(status -> {
                var rows = new ArrayList<OwnedRows>();
                for (long id : requested) rows.add(ownership(project, id));
                // Scope for the whole set succeeds before classifying even the first candidate.
                return new OwnedBatch(rows.stream().map(this::classify).toList());
            });
        } catch (BusinessException failure) {
            String code = failure.getCode();
            throw NasCopyCleanupPolicy.rejected(SCOPE.equals(code) || INVALID.equals(code) || CHANGED.equals(code)
                ? code : "NAS_COPY_PREPARATION_READ_UNAVAILABLE");
        } catch (RuntimeException unavailable) {
            throw NasCopyCleanupPolicy.rejected("NAS_COPY_PREPARATION_READ_UNAVAILABLE");
        }
    }

    private OwnedRows ownership(long project, long id) {
        var p = Map.of("object", id);
        var objects = jdbc.queryForList("SELECT * FROM data_storage_objects WHERE id=:object", p);
        NasCopyCleanupPolicy.require(objects.size() == 1, SCOPE);
        var migrations = jdbc.queryForList("""
            SELECT task.*,file.project_id AS file_project_id FROM data_object_migration_tasks task
            LEFT JOIN data_file_resources file ON file.id=task.file_id
            WHERE task.target_object_id=:object ORDER BY task.id LIMIT 10001
            """, p);
        var versions = jdbc.queryForList("""
            SELECT version.*,file.project_id AS file_project_id FROM data_file_object_versions version
            LEFT JOIN data_file_resources file ON file.id=version.file_id
            WHERE version.storage_object_id=:object ORDER BY version.id LIMIT 10001
            """, p);
        NasCopyCleanupPolicy.require(migrations.size() + versions.size() > 0
            && migrations.size() + versions.size() <= 10000, SCOPE);
        var files = new HashSet<Long>();
        for (var row : migrations) {
            NasCopyCleanupPolicy.require(number(row.get("project_id")) == project
                && number(row.get("file_project_id")) == project && number(row.get("file_id")) > 0, SCOPE);
            files.add(number(row.get("file_id")));
        }
        for (var row : versions) {
            NasCopyCleanupPolicy.require(number(row.get("file_project_id")) == project && number(row.get("file_id")) > 0, SCOPE);
            files.add(number(row.get("file_id")));
        }
        var fileRows = jdbc.queryForList("SELECT * FROM data_file_resources WHERE id IN (:files) ORDER BY id LIMIT 10001",
            Map.of("files", files));
        NasCopyCleanupPolicy.require(fileRows.size() == files.size()
            && fileRows.stream().allMatch(row -> number(row.get("project_id")) == project), SCOPE);
        var sources = jdbc.queryForList("""
            SELECT * FROM data_file_source_bindings WHERE file_id IN (:files) ORDER BY id LIMIT 10001
            """, Map.of("files", files));
        NasCopyCleanupPolicy.require(sources.size() <= 10000 && sources.stream().allMatch(row ->
            number(row.get("project_id")) == project && files.contains(number(row.get("file_id")))), SCOPE);
        return new OwnedRows(id, objects.getFirst(), migrations, versions, fileRows, sources);
    }

    private PreparedObject classify(OwnedRows rows) {
        var object = rows.object;
        if (nullableNumber(object.get("deleted")) == null || nullableNumber(object.get("delete_token")) == null)
            return retained(rows, "NAS_COPY_TARGET_CHANGED");
        NasCopyCleanupPolicy.require(number(object.get("deleted")) == 0 && number(object.get("delete_token")) == 0, CHANGED);
        if (!rows.versions.isEmpty()) return retained(rows, "NAS_COPY_REFERENCE_PRESENT");
        if (rows.files.size() != 1 || rows.migrations.stream().anyMatch(task ->
            !"COMPLETED".equals(task.get("migration_status")) || !"OBJECT_STORED".equals(task.get("storage_state"))
                || !"NAS".equals(task.get("source_provider")) || !"MINIO".equals(task.get("target_provider"))
                || !Objects.equals(object.get("source_uri_digest"), task.get("source_uri_digest"))
                || !Objects.equals(object.get("source_path_digest"), task.get("source_path_digest"))))
            return retained(rows, "NAS_COPY_MIGRATION_PROVENANCE_UNPROVEN");
        try { NasCopyCleanupPolicy.requireExactVersion(text(object.get("object_version"))); }
        catch (BusinessException missingVersion) { return retained(rows, "NAS_COPY_EXACT_VERSION_REQUIRED"); }
        Target target;
        Instant created = microTime(object.get("created_at")), updated = microTime(object.get("updated_at"));
        if (created == null || updated == null || created.isAfter(updated) || nullableNumber(object.get("size_bytes")) == null)
            return retained(rows, "NAS_COPY_TARGET_CHANGED");
        try {
            target = new Target(rows.id, text(object.get("provider")), text(object.get("bucket")), text(object.get("object_key")),
                text(object.get("object_version")), text(object.get("etag")), text(object.get("checksum")), number(object.get("size_bytes")));
        } catch (BusinessException invalidTarget) { return retained(rows, "NAS_COPY_TARGET_CHANGED"); }
        if (!"NAS".equals(object.get("source_provider")) || !"OBJECT_STORED".equals(object.get("storage_state"))
            || !"COMPLETED".equals(object.get("migration_status")) || !target.checksum().equals(object.get("checksum"))
            || !digest(object.get("source_uri_digest")) || !digest(object.get("source_path_digest"))
            || microTime(object.get("last_verified_at")) == null)
            return retained(rows, "NAS_COPY_TARGET_CHANGED");
        if (rows.sources.size() != 1) return retained(rows, "NAS_COPY_SOURCE_PROOF_REQUIRED");
        var binding = rows.sources.getFirst();
        var file = rows.files.getFirst();
        Long version = nullableNumber(binding.get("row_version")), mtime = nullableNumber(binding.get("source_mtime_millis"));
        String locator = text(binding.get("source_locator"));
        if (version == null || version < 0 || mtime == null || mtime < 0 || locator == null || locator.isBlank()
            || !Long.valueOf(target.sizeBytes()).equals(nullableNumber(binding.get("size_bytes")))
            || !target.checksum().equals(binding.get("checksum")) || !target.checksum().equals(file.get("checksum"))
            || !object.get("source_uri_digest").equals(sha(locator))
            || !object.get("source_path_digest").equals(binding.get("source_path_digest"))
            || !"NAS".equals(binding.get("source_provider")) || !"SOURCE_ACTIVE".equals(binding.get("source_state"))
            || !"NAS_SOURCE".equals(binding.get("authority_mode")) || !Long.valueOf(0).equals(nullableNumber(binding.get("deleted")))
            || !Long.valueOf(0).equals(nullableNumber(binding.get("delete_token"))) || !Long.valueOf(0).equals(nullableNumber(file.get("deleted")))
            || file.get("logical_quarantine_record_id") != null)
            return retained(rows, "NAS_COPY_SOURCE_PROOF_REQUIRED");
        return new Candidate(number(file.get("id")), number(binding.get("id")), version, mtime,
            (String) object.get("source_uri_digest"), (String) object.get("source_path_digest"), target, created, updated);
    }

    private static Retained retained(OwnedRows rows, String reason) { return new Retained(rows.id, reason); }
    private void outsideSql() {
        NasCopyCleanupPolicy.require(!TransactionSynchronizationManager.isActualTransactionActive()
            && !TransactionSynchronizationManager.isSynchronizationActive() && TransactionSynchronizationManager.getResourceMap().isEmpty(),
            "NAS_COPY_IO_TRANSACTION_FORBIDDEN");
    }
    private static String text(Object value) { return value instanceof String text ? text : null; }
    private static boolean digest(Object value) { return value instanceof String text && text.matches("[0-9a-f]{64}"); }
    private static Long nullableNumber(Object value) {
        try { return value instanceof Number ? new BigDecimal(value.toString()).longValueExact() : null; }
        catch (ArithmeticException | NumberFormatException invalid) { return null; }
    }
    private static long number(Object value) {
        Long result = nullableNumber(value); NasCopyCleanupPolicy.require(result != null, SCOPE); return result;
    }
    private static Instant microTime(Object value) {
        if (!(value instanceof Timestamp timestamp)) return null;
        Instant result = timestamp.toInstant();
        return result.equals(result.truncatedTo(ChronoUnit.MICROS)) ? result : null;
    }
    private static String sha(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException("SHA256_UNAVAILABLE"); }
    }
    private record OwnedRows(long id, Map<String,Object> object, List<Map<String,Object>> migrations,
        List<Map<String,Object>> versions, List<Map<String,Object>> files, List<Map<String,Object>> sources) { }
    sealed interface PreparedObject permits Candidate, Retained { long storageObjectId(); }
    record OwnedBatch(List<PreparedObject> objects) {
        OwnedBatch { objects = List.copyOf(objects); }
        @JsonValue private Map<String,Object> redacted() { return Map.of(); }
        @Override public String toString() { return "NasCopyOwnedBatch[redacted]"; }
    }
    record Candidate(long fileId, long sourceBindingId, long sourceRowVersion, long sourceMtimeMillis,
        String sourceUriDigest, String sourcePathDigest, Target target, Instant objectCreatedAt, Instant objectUpdatedAt)
        implements PreparedObject {
        @Override public long storageObjectId() { return target.storageObjectId(); }
        @JsonValue private Map<String,Object> redacted() { return Map.of(); }
        @Override public String toString() { return "NasCopyPreparationCandidate[redacted]"; }
    }
    record Retained(long storageObjectId, String reasonCode) implements PreparedObject {
        @JsonValue private Map<String,Object> redacted() { return Map.of(); }
        @Override public String toString() { return "NasCopyPreparationRetained[redacted]"; }
    }
}
