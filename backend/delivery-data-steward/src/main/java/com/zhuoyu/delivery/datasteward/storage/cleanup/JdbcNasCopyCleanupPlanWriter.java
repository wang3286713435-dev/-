package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQL-only persistence of server-prepared snapshots, never deletion or source-proof authority. */
final class JdbcNasCopyCleanupPlanWriter {
    private static final String INVALID = "NAS_COPY_PLAN_CREATE_INVALID";
    private static final String CHANGED = "NAS_COPY_PLAN_SNAPSHOT_CHANGED";
    private static final String SCOPE = "NAS_COPY_PLAN_SCOPE_INVALID";
    private static final String TRANSACTION = "NAS_COPY_PLAN_TRANSACTION_REQUIRED";
    private static final String CONFLICT = "NAS_COPY_IDEMPOTENCY_CONFLICT";
    private static final String UNAVAILABLE = "NAS_COPY_PLAN_WRITE_UNAVAILABLE";
    private static final Set<String> SAFE_CODES = Set.of(INVALID, CHANGED, SCOPE, TRANSACTION, CONFLICT, UNAVAILABLE);
    private static final Set<String> PLAN_STATES = Set.of("DRAFT", "RUNNING", "PAUSING", "PAUSED", "COMPLETED", "COMPLETED_WITH_ISSUES");
    private static final Set<String> RETAIN_REASONS = Set.of(
        "NAS_COPY_INSPECTION_SCOPE_INVALID", "NAS_COPY_MIGRATION_PROVENANCE_UNPROVEN",
        "NAS_COPY_OTHER_CLEANUP_REFERENCE", "NAS_COPY_OWNER_ITEM_MISMATCH", "NAS_COPY_RAW_CATALOG_CHANGED",
        "NAS_COPY_RAW_LOCATOR_UNRESOLVED", "NAS_COPY_RAW_REFERENCE_PRESENT", "NAS_COPY_RAW_SCAN_CATALOG_CHANGED",
        "NAS_COPY_READ_COMMITTED_REQUIRED", "NAS_COPY_REFERENCE_CATALOG_CHANGED",
        "NAS_COPY_REFERENCE_INSPECTION_UNAVAILABLE", "NAS_COPY_REFERENCE_PRESENT", "NAS_COPY_REFERENCE_SCAN_INCOMPLETE",
        "NAS_COPY_SHARED_PHYSICAL_KEY", "NAS_COPY_SOURCE_PROOF_REJECTED", "NAS_COPY_SOURCE_PROOF_REQUIRED",
        "NAS_COPY_TARGET_CHANGED", "NAS_COPY_TRANSACTION_REQUIRED", "NAS_COPY_EXACT_VERSION_REQUIRED");
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final TransactionTemplate existing;

    JdbcNasCopyCleanupPlanWriter(NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.clock = Objects.requireNonNull(clock);
        var manager = new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()));
        manager.setValidateExistingTransaction(true);
        this.existing = new TransactionTemplate(manager);
        existing.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        existing.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    Created create(Request request, Audit audit) {
        requireTransaction();
        try {
            return existing.execute(status -> persist(request, audit));
        } catch (RuntimeException failure) {
            String code = failure instanceof BusinessException business && SAFE_CODES.contains(business.getCode())
                ? business.getCode() : UNAVAILABLE;
            throw NasCopyCleanupPolicy.rejected(code);
        }
    }

    static String requestDigest(long project, long creator, Instant cutoff, long maxBytes, List<Long> objects) {
        NasCopyCleanupPolicy.require(project > 0 && creator > 0 && cutoff != null && maxBytes > 0
            && objects != null && !objects.isEmpty() && objects.size() <= 100
            && objects.stream().allMatch(id -> id != null && id > 0)
            && new HashSet<>(objects).size() == objects.size(), INVALID);
        return hash(List.of("nas-copy-plan-request-v1", project, creator, cutoff.toString(), maxBytes,
            objects.stream().sorted().toList()));
    }

    private Created persist(Request request, Audit audit) {
        NasCopyCleanupPolicy.require(request != null && audit != null && request.projectId > 0 && request.creatorId > 0
            && digest(request.idempotencyDigest) && digest(request.requestDigest) && micro(request.cutoffAt)
            && !request.cutoffAt.isAfter(now()) && request.maxDeleteBytes > 0
            && request.items != null && !request.items.isEmpty() && request.items.size() <= 100, INVALID);
        request.items.forEach(input -> {
            if (input instanceof Snapshot ready) validSnapshot(ready);
            else if (input instanceof RetainedRef retained) NasCopyCleanupPolicy.require(retained.storageObjectId > 0
                && RETAIN_REASONS.contains(retained.reasonCode == null ? "" : retained.reasonCode), INVALID);
            else throw NasCopyCleanupPolicy.rejected(INVALID);
        });
        var inputs = request.items.stream().sorted(Comparator.comparingLong(ItemInput::storageObjectId)).toList();
        long total = 0;
        var identities = new HashSet<String>();
        for (var input : inputs) {
            if (!(input instanceof Snapshot ready)) continue;
            NasCopyCleanupPolicy.require(identities.add(ready.target.physicalDigest()), INVALID);
            try { total = Math.addExact(total, ready.target.sizeBytes()); }
            catch (ArithmeticException overflow) { throw NasCopyCleanupPolicy.rejected(INVALID); }
        }
        NasCopyCleanupPolicy.require(total <= request.maxDeleteBytes && request.requestDigest.equals(requestDigest(
            request.projectId, request.creatorId, request.cutoffAt, request.maxDeleteBytes,
            inputs.stream().map(ItemInput::storageObjectId).toList())), INVALID);
        var scope = new MapSqlParameterSource("project", request.projectId).addValue("creator", request.creatorId)
            .addValue("idempotency", request.idempotencyDigest);
        // Same-project creation is serialized; unrelated projects never share this mutex.
        var projects = jdbc.queryForList("SELECT id FROM core_projects WHERE id=:project AND deleted=0 AND status='ACTIVE' FOR UPDATE", scope);
        NasCopyCleanupPolicy.require(projects.size() == 1, SCOPE);
        NasCopyCleanupPolicy.require(jdbc.queryForList("SELECT id FROM core_users WHERE id=:creator AND deleted=0 AND status='ACTIVE'", scope).size() == 1, SCOPE);
        var items = new ArrayList<Frozen>();
        for (var input : inputs) items.add(input instanceof Snapshot ready ? new ReadyFrozen(ready)
            : readRetained(request.projectId, (RetainedRef) input, false));
        String manifest = manifestDigest(request, items.stream().map(item -> item.tuple(null)).toList());
        for (long file : items.stream().map(Frozen::fileId).filter(Objects::nonNull).distinct().sorted().toList()) {
            NasCopyCleanupPolicy.require(jdbc.queryForList("SELECT id FROM data_file_resources WHERE id=:file AND project_id=:project FOR UPDATE",
                new MapSqlParameterSource("file", file).addValue("project", request.projectId)).size() == 1, SCOPE);
        }
        var previous = jdbc.queryForList("""
            SELECT plan_handle,request_digest,manifest_digest,row_version,status,expires_at,cutoff_at,max_delete_bytes
            FROM data_nas_copy_cleanup_plans WHERE project_id=:project AND requested_by=:creator AND idempotency_digest=:idempotency
            """, scope);
        if (!previous.isEmpty()) {
            NasCopyCleanupPolicy.require(previous.size() == 1, CONFLICT);
            var row = previous.getFirst();
            NasCopyCleanupPolicy.require(request.requestDigest.equals(row.get("request_digest"))
                && request.cutoffAt.equals(instant(row.get("cutoff_at")))
                && request.maxDeleteBytes == number(row.get("max_delete_bytes")), CONFLICT);
            NasCopyCleanupPolicy.require(row.get("plan_handle") instanceof String handle
                && handle.matches("ncp_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                && row.get("status") instanceof String state && PLAN_STATES.contains(state)
                && number(row.get("row_version")) >= 1, CHANGED);
            var saved = jdbc.queryForList("""
                SELECT item_sequence,storage_object_id,snapshot_digest,source_observed_at FROM data_nas_copy_cleanup_items
                WHERE plan_handle=:plan ORDER BY item_sequence LIMIT 101
                """, new MapSqlParameterSource("plan", row.get("plan_handle")));
            NasCopyCleanupPolicy.require(saved.size() == items.size(), CHANGED);
            var frozenTuples = new ArrayList<List<Object>>();
            for (int index = 0; index < items.size(); index++) {
                Object observed = saved.get(index).get("source_observed_at");
                frozenTuples.add(items.get(index) instanceof ReadyFrozen ready
                    ? snapshotTuple(ready.snapshot, observed == null ? null : instant(observed)) : items.get(index).tuple(null));
            }
            // Only the observation instant may refresh. Every other input still binds the original manifest.
            String originalManifest = manifestDigest(request, frozenTuples);
            NasCopyCleanupPolicy.require(originalManifest.equals(row.get("manifest_digest")), CONFLICT);
            for (var item : items) if (item instanceof ReadyFrozen ready) ready.snapshot.proof.requireDatabaseSnapshotCurrent();
            for (int index = 0; index < items.size(); index++) {
                NasCopyCleanupPolicy.require(number(saved.get(index).get("item_sequence")) == index + 1
                    && number(saved.get(index).get("storage_object_id")) == items.get(index).objectId()
                    && hash(frozenTuples.get(index)).equals(saved.get(index).get("snapshot_digest")), CHANGED);
                var item = items.get(index);
                if (item instanceof ReadyFrozen ready) NasCopyCleanupPolicy.require(jdbc.queryForList("""
                    SELECT id FROM data_file_source_bindings WHERE id=:binding AND file_id=:file AND project_id=:project FOR UPDATE
                    """, new MapSqlParameterSource("binding", ready.snapshot.sourceBindingId).addValue("file", ready.snapshot.fileId)
                        .addValue("project", request.projectId)).size() == 1, SCOPE);
                requireFrozenCurrent(request.projectId, request.cutoffAt, item);
            }
            return new Created((String) row.get("plan_handle"), originalManifest, number(row.get("row_version")),
                (String) row.get("status"), instant(row.get("expires_at")), items.size(), total, true);
        }
        // This method on the private proof is SQL-only. Never call its NAS rehash in this transaction.
        for (var item : items) if (item instanceof ReadyFrozen ready) ready.snapshot.proof.requireDatabaseSnapshotCurrent();
        var keys = new TreeMap<String, PhysicalKey>();
        for (var item : items) {
            var key = item.key();
            if (key == null) continue;
            var previousKey = keys.putIfAbsent(key.digest, key);
            NasCopyCleanupPolicy.require(previousKey == null || previousKey.bucket.equals(key.bucket)
                && previousKey.objectKey.equals(key.objectKey), CHANGED);
        }
        for (var key : keys.values()) {
            var parameters = new MapSqlParameterSource("key", key.digest).addValue("bucket", key.bucket).addValue("objectKey", key.objectKey);
            jdbc.update("""
                INSERT INTO data_nas_copy_key_fences(key_digest,provider,bucket,object_key,state)
                VALUES (:key,'MINIO',:bucket,:objectKey,'OPEN') ON DUPLICATE KEY UPDATE key_digest=key_digest
                """, parameters);
            var fence = jdbc.queryForMap("SELECT provider,bucket,object_key,state FROM data_nas_copy_key_fences WHERE key_digest=:key FOR UPDATE", parameters);
            NasCopyCleanupPolicy.require("MINIO".equals(fence.get("provider")) && key.bucket.equals(fence.get("bucket"))
                && key.objectKey.equals(fence.get("object_key")), CHANGED);
            requireUnusedKey(key);
            NasCopyCleanupPolicy.require("OPEN".equals(fence.get("state")), CHANGED);
        }
        for (var item : items.stream().sorted(Comparator.comparing(value -> value.key() == null
            ? "~" + value.objectId() : value.key().digest)).toList()) {
            requireFrozenCurrent(request.projectId, request.cutoffAt, item);
            NasCopyCleanupPolicy.require(jdbc.queryForList("SELECT item.item_handle FROM data_nas_copy_cleanup_items item "
                + "WHERE item.storage_object_id=:object AND NOT " + NasCopyCleanupPolicy.UNISSUED_RETAINED_SQL + " LIMIT 1",
                Map.of("object", item.objectId())).isEmpty(), CONFLICT);
        }
        Instant created = now();
        String handle = "ncp_" + UUID.randomUUID();
        var parameters = scope.addValue("plan", handle).addValue("request", request.requestDigest).addValue("manifest", manifest)
            .addValue("cutoff", Timestamp.from(request.cutoffAt)).addValue("expires", Timestamp.from(created.plusSeconds(86400)))
            .addValue("maxBytes", request.maxDeleteBytes).addValue("now", Timestamp.from(created));
        jdbc.update("""
            INSERT INTO data_nas_copy_cleanup_plans(plan_handle,project_id,requested_by,idempotency_digest,request_digest,
                manifest_digest,cutoff_at,expires_at,max_delete_bytes,status,row_version,created_at,updated_at)
            VALUES (:plan,:project,:creator,:idempotency,:request,:manifest,:cutoff,:expires,:maxBytes,'DRAFT',1,:now,:now)
            """, parameters);
        int sequence = 0;
        for (var item : items) {
            var values = item.parameters().addValue("plan", handle).addValue("item", "nci_" + UUID.randomUUID())
                .addValue("sequence", ++sequence).addValue("now", Timestamp.from(created));
            jdbc.update("""
                INSERT INTO data_nas_copy_cleanup_items(item_handle,plan_handle,item_sequence,storage_object_id,file_id,
                    source_binding_id,source_row_version,source_mtime_millis,source_uri_digest,source_path_digest,source_observed_at,
                    provider,bucket,object_key,physical_version,etag,checksum,size_bytes,object_created_at,object_updated_at,
                    key_digest,physical_digest,provider_digest,snapshot_digest,status,reason_code,created_at,updated_at)
                VALUES (:item,:plan,:sequence,:object,:file,:binding,:sourceVersion,:mtime,:uri,:path,:observed,
                    :provider,:bucket,:objectKey,:version,:etag,:checksum,:size,:objectCreated,:objectUpdated,
                    :key,:physical,:providerDigest,:snapshot,:state,:reason,:now,:now)
                """, values);
        }
        var receipt = new Created(handle, manifest, 1, "DRAFT", created.plusSeconds(86400), items.size(), total, false);
        audit.created(receipt);
        requireTransaction();
        NasCopyCleanupPolicy.require(jdbc.queryForList("SELECT id FROM core_projects WHERE id=:project AND deleted=0 AND status='ACTIVE'", scope).size() == 1, SCOPE);
        // Audit callbacks may take time. Reread the frozen tuple, not just the earlier success flag.
        for (var item : items) {
            if (item instanceof ReadyFrozen ready) ready.snapshot.proof.requireDatabaseSnapshotCurrent();
            requireFrozenCurrent(request.projectId, request.cutoffAt, item);
        }
        return receipt;
    }

    private void requireCurrent(long project, Instant cutoff, Snapshot item) {
        var values = itemParameters(item).addValue("project", project);
        var objects = jdbc.queryForList("SELECT * FROM data_storage_objects WHERE id=:object FOR UPDATE", values);
        NasCopyCleanupPolicy.require(objects.size() == 1, CHANGED);
        var object = objects.getFirst();
        Target target = item.target;
        NasCopyCleanupPolicy.require(target.provider().equals(object.get("provider")) && target.bucket().equals(object.get("bucket"))
            && target.objectKey().equals(object.get("object_key")) && target.versionId().equals(object.get("object_version"))
            && target.etag().equals(object.get("etag")) && target.checksum().equals(object.get("checksum"))
            && target.sizeBytes() == number(object.get("size_bytes")) && item.objectCreatedAt.equals(instant(object.get("created_at")))
            && item.objectUpdatedAt.equals(instant(object.get("updated_at"))) && "NAS".equals(object.get("source_provider"))
            && item.sourcePathDigest.equals(object.get("source_path_digest")) && number(object.get("deleted")) == 0
            && number(object.get("delete_token")) == 0, CHANGED);
        if (item.state == NasCopyCleanupPolicy.ItemState.READY) {
            NasCopyCleanupPolicy.require("OBJECT_STORED".equals(object.get("storage_state"))
                && "COMPLETED".equals(object.get("migration_status")) && !item.objectCreatedAt.isAfter(cutoff)
                && !item.objectUpdatedAt.isAfter(cutoff) && !instant(object.get("last_verified_at")).isAfter(cutoff), CHANGED);
        }
        var bindings = jdbc.queryForList("""
            SELECT source.*,file.checksum AS file_checksum,file.deleted AS file_deleted,file.logical_quarantine_record_id
            FROM data_file_source_bindings source JOIN data_file_resources file
                ON file.id=source.file_id AND file.project_id=source.project_id
            WHERE source.id=:binding AND source.file_id=:file AND source.project_id=:project FOR UPDATE
            """, values);
        NasCopyCleanupPolicy.require(bindings.size() == 1, SCOPE);
        var source = bindings.getFirst();
        NasCopyCleanupPolicy.require(number(source.get("row_version")) == item.sourceRowVersion
            && number(source.get("source_mtime_millis")) == item.sourceMtimeMillis && number(source.get("size_bytes")) == target.sizeBytes()
            && target.checksum().equals(source.get("checksum")) && target.checksum().equals(source.get("file_checksum"))
            && item.sourcePathDigest.equals(source.get("source_path_digest")) && source.get("source_locator") instanceof String locator
            && item.sourceUriDigest.equals(sha(locator.getBytes(StandardCharsets.UTF_8)))
            && "NAS".equals(source.get("source_provider")) && "SOURCE_ACTIVE".equals(source.get("source_state"))
            && "NAS_SOURCE".equals(source.get("authority_mode")) && number(source.get("deleted")) == 0
            && number(source.get("delete_token")) == 0 && number(source.get("file_deleted")) == 0
            && source.get("logical_quarantine_record_id") == null, CHANGED);
        requireObjectScope(project, item);
        requireFreshProof(item);
    }

    private void requireObjectScope(long project, Snapshot item) {
        // Storage objects have no project column. Every persisted file association must agree.
        var owners = jdbc.queryForList("""
            SELECT project_id,file_id FROM data_object_migration_tasks WHERE target_object_id=:object
            UNION ALL
            SELECT file.project_id,version.file_id FROM data_file_object_versions version
                LEFT JOIN data_file_resources file ON file.id=version.file_id WHERE version.storage_object_id=:object
            LIMIT 10001
            """, Map.of("object", item.target.storageObjectId()));
        NasCopyCleanupPolicy.require(!owners.isEmpty() && owners.size() <= 10000
            && owners.stream().allMatch(row -> number(row.get("project_id")) == project && number(row.get("file_id")) == item.fileId), SCOPE);
    }

    private void requireFrozenCurrent(long project, Instant cutoff, Frozen item) {
        if (item instanceof ReadyFrozen ready) requireCurrent(project, cutoff, ready.snapshot);
        else {
            var retained = (RetainedFrozen) item;
            var reread = readRetained(project, retained.reference, true);
            NasCopyCleanupPolicy.require(retained.tuple(null).equals(reread.tuple(null)), CHANGED);
        }
    }

    private RetainedFrozen readRetained(long project, RetainedRef reference, boolean lockObject) {
        var objects = jdbc.queryForList("""
            SELECT id,provider,bucket,object_key,object_version,etag,checksum,size_bytes,source_provider,
                source_uri_digest,source_path_digest,storage_state,migration_status,created_at,updated_at,
                last_verified_at,deleted,delete_token FROM data_storage_objects WHERE id=:object
            """ + (lockObject ? " FOR UPDATE" : ""), Map.of("object", reference.storageObjectId));
        NasCopyCleanupPolicy.require(objects.size() == 1, SCOPE);
        var object = objects.getFirst();
        var owners = jdbc.queryForList("""
            SELECT * FROM (
                SELECT 'MIGRATION' AS origin,task.id AS owner_id,task.project_id,task.file_id,file.project_id AS file_project_id
                FROM data_object_migration_tasks task LEFT JOIN data_file_resources file ON file.id=task.file_id
                WHERE task.target_object_id=:object
                UNION ALL
                SELECT 'VERSION' AS origin,version.id AS owner_id,file.project_id,version.file_id,file.project_id AS file_project_id
                FROM data_file_object_versions version LEFT JOIN data_file_resources file ON file.id=version.file_id
                WHERE version.storage_object_id=:object
            ) owner_refs ORDER BY origin,owner_id LIMIT 10001
            """, Map.of("object", reference.storageObjectId));
        NasCopyCleanupPolicy.require(!owners.isEmpty() && owners.size() <= 10000 && owners.stream().allMatch(row ->
            number(row.get("project_id")) == project && number(row.get("file_project_id")) == project
                && number(row.get("file_id")) > 0), SCOPE);
        var files = new ArrayList<Map<String, Object>>();
        for (long file : owners.stream().map(row -> number(row.get("file_id"))).distinct().sorted().toList()) {
            var rows = jdbc.queryForList("""
                SELECT id,project_id,checksum,deleted,logical_quarantine_record_id FROM data_file_resources
                WHERE id=:file AND project_id=:project FOR UPDATE
                """, Map.of("file", file, "project", project));
            NasCopyCleanupPolicy.require(rows.size() == 1, SCOPE);
            files.add(rows.getFirst());
        }
        Long fileId = files.size() == 1 ? number(files.getFirst().get("id")) : null;
        Map<String, Object> source = null;
        String sourceState = "AMBIGUOUS_FILE";
        if (fileId != null) {
            // Two rows prove ambiguity. Do not pick a supposedly active row from historical bindings.
            var rows = jdbc.queryForList("""
                SELECT id,project_id,file_id,row_version,size_bytes,source_mtime_millis,checksum,source_path_digest,
                    source_locator,source_provider,source_state,authority_mode,deleted,delete_token
                FROM data_file_source_bindings WHERE file_id=:file ORDER BY id LIMIT 2 FOR UPDATE
                """, Map.of("file", fileId));
            NasCopyCleanupPolicy.require(rows.stream().allMatch(row -> number(row.get("project_id")) == project
                && number(row.get("file_id")) == fileId), SCOPE);
            if (rows.size() == 1) { source = rows.getFirst(); sourceState = "BOUND_UNPROVEN"; }
            else sourceState = rows.isEmpty() ? "MISSING" : "AMBIGUOUS_BINDING";
        }
        return new RetainedFrozen(reference, object, owners, files, fileId, sourceState, source,
            physicalKey(text(object.get("bucket")), text(object.get("object_key"))));
    }

    private static PhysicalKey physicalKey(String bucket, String key) {
        if (bucket == null || key == null) return null;
        NasCopyCleanupPolicy.require(StandardCharsets.UTF_8.newEncoder().canEncode(bucket)
            && StandardCharsets.UTF_8.newEncoder().canEncode(key), CHANGED);
        String digest;
        try { digest = NasCopyCleanupPolicy.keyDigest("MINIO", bucket, key); }
        catch (BusinessException unknownShape) {
            // A separate metadata-only mutex never turns an unresolved raw key into a Delete Target.
            digest = hash(List.of("nas-copy-retained-key-v1", bucket, key));
        }
        return new PhysicalKey(bucket, key, digest);
    }

    private void requireUnusedKey(PhysicalKey key) {
        // The key fence is already locked. SQL may use padded/case-insensitive comparison;
        // compare every bounded candidate exactly in Java, without trimming or decoding locators.
        var candidates = jdbc.queryForList("""
            SELECT item.key_digest,item.bucket,item.object_key FROM data_nas_copy_cleanup_items item
            WHERE (item.key_digest=:key OR (item.bucket=:bucket AND item.object_key=:objectKey)) AND NOT
            """ + NasCopyCleanupPolicy.UNISSUED_RETAINED_SQL + " LIMIT 10001",
            Map.of("key", key.digest, "bucket", key.bucket, "objectKey", key.objectKey));
        NasCopyCleanupPolicy.require(candidates.size() <= 10000 && candidates.stream().noneMatch(row ->
            key.digest.equals(row.get("key_digest")) || key.bucket.equals(text(row.get("bucket")))
                && key.objectKey.equals(text(row.get("object_key")))), CONFLICT);
    }

    private static Map<String, Object> canonicalRow(Map<String, Object> row) {
        var result = new TreeMap<String, Object>();
        for (var entry : row.entrySet()) {
            Object value = entry.getValue();
            NasCopyCleanupPolicy.require(value == null || value instanceof String || value instanceof Number
                || value instanceof Boolean || value instanceof Timestamp, CHANGED);
            result.put(entry.getKey(), value instanceof Timestamp timestamp ? timestamp.toInstant().toString() : value);
        }
        return result;
    }

    private static String text(Object value) {
        NasCopyCleanupPolicy.require(value == null || value instanceof String, CHANGED);
        return (String) value;
    }

    private static String ascii(Object value, int length) {
        String text = text(value);
        return text != null && text.length() <= length && text.chars().allMatch(character -> character <= 127) ? text : null;
    }

    private static Long nullableNumber(Object value) { return value == null ? null : number(value); }
    private static Long nonnegativeNumber(Object value) {
        if (value == null) return null;
        NasCopyCleanupPolicy.require(value instanceof Number, CHANGED);
        try {
            long result = new BigDecimal(value.toString()).longValueExact();
            return result < 0 ? null : result;
        } catch (ArithmeticException unavailable) { return null; }
    }
    private static Timestamp nullableTimestamp(Object value) {
        NasCopyCleanupPolicy.require(value == null || value instanceof Timestamp, CHANGED);
        return (Timestamp) value;
    }

    private interface Frozen {
        long objectId();
        Long fileId();
        PhysicalKey key();
        List<Object> tuple(Instant observed);
        MapSqlParameterSource parameters();
    }

    private record PhysicalKey(String bucket, String objectKey, String digest) { }

    private record ReadyFrozen(Snapshot snapshot) implements Frozen {
        @Override public long objectId() { return snapshot.target.storageObjectId(); }
        @Override public Long fileId() { return snapshot.fileId; }
        @Override public PhysicalKey key() { return physicalKey(snapshot.target.bucket(), snapshot.target.objectKey()); }
        @Override public List<Object> tuple(Instant observed) { return observed == null ? snapshotTuple(snapshot) : snapshotTuple(snapshot, observed); }
        @Override public MapSqlParameterSource parameters() { return itemParameters(snapshot); }
        @Override public String toString() { return "NasCopyCleanupReadyFrozen[redacted]"; }
    }

    private record RetainedFrozen(RetainedRef reference, Map<String, Object> object, List<Map<String, Object>> owners,
        List<Map<String, Object>> files, Long fileId, String sourceState, Map<String, Object> source, PhysicalKey key) implements Frozen {
        @Override public long objectId() { return reference.storageObjectId; }
        @Override public List<Object> tuple(Instant ignored) {
            return Arrays.asList("nas-copy-retained-item-v1", objectId(), reference.reasonCode, canonicalRow(object),
                owners.stream().map(JdbcNasCopyCleanupPlanWriter::canonicalRow).toList(),
                files.stream().map(JdbcNasCopyCleanupPlanWriter::canonicalRow).toList(), sourceState,
                source == null ? null : canonicalRow(source));
        }
        @Override public MapSqlParameterSource parameters() {
            Object path = source == null ? object.get("source_path_digest") : source.get("source_path_digest");
            String locator = source == null ? null : text(source.get("source_locator"));
            String uri = locator == null ? ascii(object.get("source_uri_digest"), 128) : sha(locator.getBytes(StandardCharsets.UTF_8));
            String physical = null;
            try {
                physical = NasCopyCleanupPolicy.identityDigest(text(object.get("provider")), text(object.get("bucket")),
                    text(object.get("object_key")), text(object.get("object_version")));
            } catch (BusinessException noExactIdentity) { /* Retained metadata is not a deletion target. */ }
            return new MapSqlParameterSource("object", objectId()).addValue("file", fileId)
                .addValue("binding", source == null ? null : nullableNumber(source.get("id")))
                .addValue("sourceVersion", source == null ? null : nonnegativeNumber(source.get("row_version")))
                .addValue("mtime", source == null ? null : nullableNumber(source.get("source_mtime_millis")))
                .addValue("uri", uri).addValue("path", ascii(path, 128)).addValue("observed", null)
                .addValue("provider", ascii(object.get("provider"), 32)).addValue("bucket", text(object.get("bucket")))
                .addValue("objectKey", text(object.get("object_key"))).addValue("version", ascii(object.get("object_version"), 255))
                .addValue("etag", text(object.get("etag"))).addValue("checksum", ascii(object.get("checksum"), 64))
                .addValue("size", nonnegativeNumber(object.get("size_bytes")))
                .addValue("objectCreated", nullableTimestamp(object.get("created_at")))
                .addValue("objectUpdated", nullableTimestamp(object.get("updated_at")))
                .addValue("key", key == null ? null : key.digest).addValue("physical", physical).addValue("providerDigest", null)
                .addValue("snapshot", hash(tuple(null))).addValue("state", "RETAINED").addValue("reason", reference.reasonCode);
        }
        @JsonValue private Map<String, Object> safeJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupRetainedFrozen[redacted]"; }
    }

    private static void validSnapshot(Snapshot item) {
        NasCopyCleanupPolicy.require(item != null && item.target != null && item.fileId > 0 && item.sourceBindingId > 0
            && item.sourceRowVersion >= 0 && item.sourceMtimeMillis >= 0 && digest(item.sourceUriDigest) && digest(item.sourcePathDigest)
            && digest(item.providerDigest) && micro(item.objectCreatedAt) && micro(item.objectUpdatedAt)
            && !item.objectCreatedAt.isAfter(item.objectUpdatedAt) && (item.sourceObservedAt == null || micro(item.sourceObservedAt))
            && item.state == NasCopyCleanupPolicy.ItemState.READY && item.reasonCode == null && item.proof != null, INVALID);
    }

    private void requireFreshProof(Snapshot item) {
        if (item.state != NasCopyCleanupPolicy.ItemState.READY) return;
        var proof = item.proof;
        Instant now = clock.instant();
        Instant observed = proof == null ? null : proof.observedAt();
        NasCopyCleanupPolicy.require(proof != null && item.sourceObservedAt != null && observed != null
            && item.sourceObservedAt.equals(observed.truncatedTo(ChronoUnit.MICROS))
            && !observed.isAfter(now) && !observed.isBefore(now.minusSeconds(300))
            && proof.sourceBindingId() == item.sourceBindingId && proof.sourceRowVersion() == item.sourceRowVersion
            && proof.sourceMtimeMillis() == item.sourceMtimeMillis && proof.sizeBytes() == item.target.sizeBytes()
            && item.target.checksum().equals(proof.checksum()) && item.sourceUriDigest.equals(proof.sourceLocatorDigest()), CHANGED);
    }

    private static List<Object> snapshotTuple(Snapshot item) {
        return snapshotTuple(item, item.sourceObservedAt);
    }

    private static List<Object> snapshotTuple(Snapshot item, Instant observed) {
        Target target = item.target;
        return Arrays.asList("nas-copy-plan-item-v1", target.storageObjectId(), item.fileId, item.sourceBindingId,
            item.sourceRowVersion, item.sourceMtimeMillis, item.sourceUriDigest, item.sourcePathDigest,
            observed == null ? null : observed.toString(), target.provider(), target.bucket(),
            target.objectKey(), target.versionId(), target.etag(), target.checksum(), target.sizeBytes(),
            item.objectCreatedAt.toString(), item.objectUpdatedAt.toString(), target.keyDigest(), target.physicalDigest(),
            item.providerDigest, item.state.name(), item.reasonCode);
    }

    private static String manifestDigest(Request request, List<List<Object>> tuples) {
        return hash(List.of("nas-copy-plan-manifest-v1", request.projectId, request.creatorId,
            request.idempotencyDigest, request.requestDigest, request.cutoffAt.toString(), request.maxDeleteBytes, tuples));
    }

    private static MapSqlParameterSource itemParameters(Snapshot item) {
        Target target = item.target;
        return new MapSqlParameterSource("object", target.storageObjectId()).addValue("file", item.fileId)
            .addValue("binding", item.sourceBindingId).addValue("sourceVersion", item.sourceRowVersion)
            .addValue("mtime", item.sourceMtimeMillis).addValue("uri", item.sourceUriDigest).addValue("path", item.sourcePathDigest)
            .addValue("observed", item.sourceObservedAt == null ? null : Timestamp.from(item.sourceObservedAt))
            .addValue("provider", target.provider()).addValue("bucket", target.bucket()).addValue("objectKey", target.objectKey())
            .addValue("version", target.versionId()).addValue("etag", target.etag()).addValue("checksum", target.checksum())
            .addValue("size", target.sizeBytes()).addValue("objectCreated", Timestamp.from(item.objectCreatedAt))
            .addValue("objectUpdated", Timestamp.from(item.objectUpdatedAt)).addValue("key", target.keyDigest())
            .addValue("physical", target.physicalDigest()).addValue("providerDigest", item.providerDigest)
            .addValue("snapshot", hash(snapshotTuple(item))).addValue("state", item.state.name()).addValue("reason", item.reasonCode);
    }

    private void requireTransaction() {
        try {
            NasCopyCleanupPolicy.require(TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && Integer.valueOf(Connection.TRANSACTION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()), TRANSACTION);
            existing.executeWithoutResult(status -> { });
            var source = jdbc.getJdbcTemplate().getDataSource();
            Boolean bound = jdbc.getJdbcTemplate().execute((ConnectionCallback<Boolean>) connection ->
                DataSourceUtils.isConnectionTransactional(DataSourceUtils.getTargetConnection(connection), source)
                    && !connection.getAutoCommit() && connection.getTransactionIsolation() == Connection.TRANSACTION_READ_COMMITTED);
            NasCopyCleanupPolicy.require(Boolean.TRUE.equals(bound), TRANSACTION);
        } catch (RuntimeException wrongTransaction) { throw NasCopyCleanupPolicy.rejected(TRANSACTION); }
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static boolean micro(Instant value) { return value != null && value.equals(value.truncatedTo(ChronoUnit.MICROS)); }
    private static long number(Object value) {
        NasCopyCleanupPolicy.require(value instanceof Number, CHANGED);
        try { return new BigDecimal(value.toString()).longValueExact(); }
        catch (RuntimeException invalid) { throw NasCopyCleanupPolicy.rejected(CHANGED); }
    }
    private static Instant instant(Object value) {
        NasCopyCleanupPolicy.require(value instanceof Timestamp, CHANGED);
        return ((Timestamp) value).toInstant();
    }
    private static String hash(Object tuple) {
        try { return sha(new ObjectMapper().writeValueAsBytes(tuple)); }
        catch (Exception invalid) { throw NasCopyCleanupPolicy.rejected(INVALID); }
    }
    private static String sha(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception unavailable) { throw NasCopyCleanupPolicy.rejected(UNAVAILABLE); }
    }

    record Request(long projectId, long creatorId, String idempotencyDigest, String requestDigest,
        Instant cutoffAt, long maxDeleteBytes, List<? extends ItemInput> items) {
        Request {
            NasCopyCleanupPolicy.require(items == null || items.stream().allMatch(Objects::nonNull), INVALID);
            items = items == null ? null : List.copyOf(items);
        }
        @JsonValue private Map<String, Object> safeJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupPlanRequest[redacted]"; }
    }

    record Snapshot(long fileId, long sourceBindingId, long sourceRowVersion, long sourceMtimeMillis,
        String sourceUriDigest, String sourcePathDigest, Instant sourceObservedAt, Target target,
        Instant objectCreatedAt, Instant objectUpdatedAt, String providerDigest,
        NasCopyCleanupPolicy.ItemState state, String reasonCode, VerifiedNasProof proof) implements ItemInput {
        Snapshot { sourceObservedAt = sourceObservedAt == null ? null : sourceObservedAt.truncatedTo(ChronoUnit.MICROS); }
        @JsonValue private Map<String, Object> safeJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupPlanSnapshot[redacted]"; }
        @Override public long storageObjectId() { return target == null ? 0 : target.storageObjectId(); }
    }

    sealed interface ItemInput permits Snapshot, RetainedRef { long storageObjectId(); }

    record RetainedRef(long storageObjectId, String reasonCode) implements ItemInput {
        @JsonValue private Map<String, Object> safeJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupRetainedRef[redacted]"; }
    }

    /** The trusted owner writes audit SQL on the caller's bound connection; no network/source I/O. */
    @FunctionalInterface interface Audit { void created(Created receipt); }

    /** totalBytes is the READY candidate budget, never reclaimed space or unknown retained sizes. */
    record Created(String planHandle, String manifestDigest, long rowVersion, String status,
        Instant expiresAt, long itemCount, long totalBytes, boolean replayed) { }
}
