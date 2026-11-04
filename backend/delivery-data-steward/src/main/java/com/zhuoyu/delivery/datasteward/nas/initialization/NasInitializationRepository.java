package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRoot;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class NasInitializationRepository {
    // Correlated current-epoch probes use the intake work index and keep all read surfaces consistent.
    // Old terminal counters are not rewritten: their current inventory is the authoritative read projection.
    private static final String RUN_SELECT = """
        SELECT run.*,intake_inventory.inventory_pass AS current_inventory_pass,
          (SELECT COUNT(*) FROM data_nas_intake_entries entry
           WHERE entry.run_handle=run.run_handle AND entry.scan_epoch=intake_inventory.scan_epoch
             AND entry.entry_kind='FILE' AND entry.exclusion_reason IS NULL
             AND entry.publication_state IN ('FAILED','SECURITY_BLOCKED')) AS current_problem_count,
          EXISTS(SELECT 1 FROM data_nas_intake_entries entry
           WHERE entry.run_handle=run.run_handle AND entry.scan_epoch=intake_inventory.scan_epoch
             AND entry.publication_state='SECURITY_BLOCKED') AS current_security_blocked,
          EXISTS(SELECT 1 FROM data_nas_intake_entries entry
           WHERE entry.run_handle=run.run_handle AND entry.scan_epoch=intake_inventory.scan_epoch
             AND entry.publication_state IN ('PENDING','REGISTERED','WAITING','FAILED')) AS current_recoverable_work
        FROM data_nas_initialization_runs run
        LEFT JOIN data_nas_intake_inventory intake_inventory ON intake_inventory.run_handle=run.run_handle
        """;
    private final NamedParameterJdbcTemplate jdbc;
    private final NasIntakeDeferredSummaryReader deferred;

    public NasInitializationRepository(NamedParameterJdbcTemplate jdbc) {
        this(jdbc,new NasIntakeDeferredSummaryReader(jdbc,34359738368L));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public NasInitializationRepository(NamedParameterJdbcTemplate jdbc,NasIntakeDeferredSummaryReader deferred) {
        this.jdbc=jdbc;
        this.deferred=deferred;
    }

    void lockProject(long project) { new NasLegacyExecutionFence(jdbc).lockProject(project); }

    Root root(String handle, boolean lock) {
        var rows = jdbc.query("SELECT * FROM data_nas_initialization_roots WHERE project_handle=:handle"
            + (lock ? " FOR UPDATE" : ""), Map.of("handle", handle), NasInitializationRepository::rootRow);
        if (rows.size() != 1) throw conflict("NAS_INITIALIZATION_NOT_FOUND", HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    Root findRootByProject(long projectId) {
        var rows = jdbc.query("SELECT * FROM data_nas_initialization_roots WHERE project_id=:project",
            Map.of("project", projectId), NasInitializationRepository::rootRow);
        if (rows.size() > 1) throw conflict("NAS_INITIALIZATION_STATE_INVALID");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    NasInitializationRun currentRun(Root root) {
        var rows = jdbc.query(RUN_SELECT + " WHERE run.project_id=:project AND generation=:generation",
            Map.of("project", root.projectId(), "generation", root.latestGeneration()), (rs, index) -> runRow(root, rs));
        if (rows.size() != 1) throw conflict("NAS_INITIALIZATION_STATE_INVALID");
        return withDeferred(rows).getFirst();
    }

    java.util.List<Root> findRootsByProjects(java.util.List<Long> projects) {
        if (projects == null || projects.isEmpty() || projects.size() > 50)
            throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        return jdbc.query("SELECT * FROM data_nas_initialization_roots WHERE project_id IN (:projects)",
            Map.of("projects", projects), NasInitializationRepository::rootRow);
    }

    Map<Long, NasInitializationRun> currentRuns(java.util.List<Root> roots) {
        if (roots.isEmpty()) return Map.of();
        if (roots.size() > 50) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        var rootById = roots.stream().collect(java.util.stream.Collectors.toMap(Root::projectId, java.util.function.Function.identity()));
        var runs = jdbc.query(RUN_SELECT + """
            JOIN data_nas_initialization_roots root ON root.project_id=run.project_id AND root.latest_generation=run.generation
            WHERE run.project_id IN (:projects)
            """, Map.of("projects", rootById.keySet()), (rs, index) -> {
                var root = rootById.get(rs.getLong("project_id"));
                if (root == null || root.latestGeneration() != rs.getLong("generation"))
                    throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
                return new java.util.AbstractMap.SimpleImmutableEntry<>(root.projectId(), runRow(root, rs));
            });
        var result = new java.util.HashMap<Long, NasInitializationRun>();
        for (var run : runs) {
            if (result.put(run.getKey(), run.getValue()) != null) throw conflict("NAS_INITIALIZATION_STATE_INVALID");
        }
        for (var root : roots) {
            if (root.latestGeneration() > 0 && !result.containsKey(root.projectId())) throw conflict("NAS_INITIALIZATION_STATE_INVALID");
        }
        var enriched=withDeferred(java.util.List.copyOf(result.values()));
        var byHandle=enriched.stream().collect(java.util.stream.Collectors.toMap(NasInitializationRun::runHandle,
            java.util.function.Function.identity()));
        result.replaceAll((project,run) -> byHandle.get(run.runHandle()));
        return Map.copyOf(result);
    }

    RegisteredRoot register(long project, long mapping, String mappingDigest, String identity, String rules) {
        var rows = jdbc.query("SELECT * FROM data_nas_initialization_roots WHERE project_id=:project FOR UPDATE",
            Map.of("project", project), NasInitializationRepository::rootRow);
        if (!rows.isEmpty()) {
            Root root = rows.getFirst();
            if (root.mappingId() != mapping || !root.mappingDigest().equals(mappingDigest)
                || !root.identity().equals(identity) || !root.rules().equals(rules)) {
                throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            }
            return new RegisteredRoot(root, false);
        }
        String handle = "nsp_" + UUID.randomUUID();
        jdbc.update("""
            INSERT INTO data_nas_initialization_roots(project_id,project_handle,mapping_id,mapping_path_digest,root_identity_digest,rule_version)
            VALUES (:project,:handle,:mapping,:mappingDigest,:identity,:rules)
            """, Map.of("project", project, "handle", handle, "mapping", mapping, "mappingDigest", mappingDigest, "identity", identity, "rules", rules));
        return new RegisteredRoot(root(handle, true), true);
    }

    Root rebind(Root root, String nextDigest, long actor) {
        var active = jdbc.queryForList("""
            SELECT run_handle,row_version FROM data_nas_initialization_runs WHERE active_project_id=:project FOR UPDATE
            """, Map.of("project", root.projectId()));
        for (var run : active) {
            String handle = (String) run.get("run_handle");
            long version = ((Number) run.get("row_version")).longValue();
            int changed = jdbc.update("""
                UPDATE data_nas_initialization_runs SET status='CANCELLED',lease_epoch=lease_epoch+1,
                    lease_token_digest=NULL,lease_expires_at=NULL,worker_handle=NULL,row_version=row_version+1
                WHERE run_handle=:handle AND row_version=:version
                """, Map.of("handle", handle, "version", version));
            if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
            event(handle, version + 1, "CANCELLED", actor);
        }
        int changed = jdbc.update("""
            UPDATE data_nas_initialization_roots SET mapping_path_digest=:digest,
                latest_generation=latest_generation+1,row_version=row_version+1
            WHERE project_id=:project AND row_version=:version
            """, Map.of("digest", nextDigest, "project", root.projectId(), "version", root.rowVersion()));
        if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        return root(root.handle(), true);
    }

    String requireMapping(long project, long mapping) {
        var rows = jdbc.queryForList("""
            SELECT SHA2(mapping.nas_path,256) FROM data_asset_project_path_mappings mapping
            JOIN core_projects project ON project.id=mapping.project_id AND project.deleted=0 AND project.status='ACTIVE'
              AND COALESCE(project.asset_status,'ACTIVE')<>'ARCHIVED'
            WHERE mapping.id=:mapping AND mapping.project_id=:project AND mapping.deleted=0 AND mapping.enabled=1 AND mapping.provider_code='NAS'
            FOR SHARE
            """, Map.of("mapping", mapping, "project", project), String.class);
        if (rows.size() != 1) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
        return rows.getFirst();
    }

    StartedRun start(Root root, long actor, long expected, String key, String request, String mode) {
        var parameters = new MapSqlParameterSource("project", root.projectId()).addValue("actor", actor)
            .addValue("key", key).addValue("request", request);
        var existing = jdbc.queryForList("""
            SELECT run_handle,request_digest FROM data_nas_initialization_runs
            WHERE project_id=:project AND requested_by=:actor AND idempotency_digest=:key
            """, parameters);
        if (!existing.isEmpty()) {
            if (!request.equals(existing.getFirst().get("request_digest"))) throw conflict("NAS_INITIALIZATION_IDEMPOTENCY_CONFLICT");
            return new StartedRun(run(root, (String) existing.getFirst().get("run_handle")), false);
        }
        if (root.rowVersion() != expected) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_initialization_runs WHERE active_project_id=:project)
            """, parameters, Boolean.class))) throw conflict("NAS_INITIALIZATION_PROJECT_BUSY");
        String handle = "nsr_" + UUID.randomUUID();
        parameters.addValue("handle", handle).addValue("generation", root.latestGeneration() + 1)
            .addValue("identity", root.identity()).addValue("rules", root.rules()).addValue("mode", mode);
        jdbc.update("""
            INSERT INTO data_nas_initialization_runs(run_handle,project_id,generation,mode,
                root_identity_digest,rule_version,idempotency_digest,request_digest,requested_by)
            VALUES (:handle,:project,:generation,:mode,:identity,:rules,:key,:request,:actor)
            """, parameters);
        int changed = jdbc.update("""
            UPDATE data_nas_initialization_roots SET latest_generation=:generation,row_version=row_version+1
            WHERE project_id=:project AND row_version=:expected
            """, parameters.addValue("expected", expected));
        if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        event(handle, 0, "STARTED", actor);
        return new StartedRun(run(root(root.handle(), true), handle), true);
    }

    NasInitializationRun run(Root root, String handle) {
        var rows = jdbc.query(RUN_SELECT + """
            WHERE run.run_handle=:handle AND run.project_id=:project
            """, Map.of("handle", handle, "project", root.projectId()), (rs, index) -> runRow(root, rs));
        if (rows.size() != 1) throw conflict("NAS_INITIALIZATION_NOT_FOUND", HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    // Presentation-only: internal lease/checkpoint paths must keep using the lightweight run().
    NasInitializationRun runView(Root root, String handle) {
        return withDeferred(java.util.List.of(run(root,handle))).getFirst();
    }

    com.zhuoyu.delivery.shared.contract.nas.NasInitializationRunPage history(Root root, Long beforeGeneration, int limit) {
        requireHistoryPage(beforeGeneration, limit);
        var params = new MapSqlParameterSource("project", root.projectId()).addValue("latest", root.latestGeneration()).addValue("limit", limit + 1);
        if (beforeGeneration != null) params.addValue("before", beforeGeneration);
        var rows = jdbc.query(RUN_SELECT + " WHERE run.project_id=:project AND generation<=:latest"
            + (beforeGeneration == null ? "" : " AND generation<:before") + " ORDER BY generation DESC LIMIT :limit",
            params, (rs, index) -> runRow(root, rs));
        if (rows == null || rows.size() > limit + 1) throw conflict("NAS_INITIALIZATION_HISTORY_CHANGED");
        Long previous = null;
        for (var run : rows) {
            if (run == null || !root.handle().equals(run.projectHandle()) || run.generation() < 1 || run.generation() > root.latestGeneration()
                || beforeGeneration != null && run.generation() >= beforeGeneration || previous != null && run.generation() >= previous)
                throw conflict("NAS_INITIALIZATION_HISTORY_CHANGED");
            previous = run.generation();
        }
        var items = withDeferred(rows.subList(0, Math.min(limit, rows.size())));
        return new com.zhuoyu.delivery.shared.contract.nas.NasInitializationRunPage(items,
            rows.size() > limit ? items.getLast().generation() : null);
    }

    private java.util.List<NasInitializationRun> withDeferred(java.util.List<NasInitializationRun> runs) {
        var result=new java.util.ArrayList<NasInitializationRun>(runs.size());
        for(int start=0;start<runs.size();start+=NasIntakeDeferredSummaryReader.BATCH_SIZE) {
            var batch=runs.subList(start,Math.min(runs.size(),start+NasIntakeDeferredSummaryReader.BATCH_SIZE));
            var summaries=deferred.read(batch.stream().map(NasInitializationRun::runHandle).toList());
            batch.forEach(run -> result.add(run.withDeferred(summaries.get(run.runHandle()))));
        }
        return java.util.List.copyOf(result);
    }

    static void requireHistoryPage(Long beforeGeneration, int limit) {
        if (beforeGeneration != null && beforeGeneration < 1 || limit < 1 || limit > 100)
            throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
    }

    private static NasInitializationRun runRow(Root root, ResultSet rs) throws SQLException {
        var status = NasInitializationStatus.valueOf(rs.getString("status"));
        var phase = NasInitializationPhase.valueOf(rs.getString("phase"));
        boolean latest = rs.getLong("generation") == root.latestGeneration();
        boolean securityOnly = phase == NasInitializationPhase.OBJECTIFY
            && "COMPLETE".equals(rs.getString("current_inventory_pass"))
            && rs.getBoolean("current_security_blocked") && !rs.getBoolean("current_recoverable_work");
        return new NasInitializationRun(root.handle(), rs.getString("run_handle"), rs.getLong("generation"), rs.getLong("row_version"),
            rs.getString("mode"), status, phase, progress(rs),
            rs.getTimestamp("updated_at").toInstant(),
            latest && (status == NasInitializationStatus.QUEUED || status == NasInitializationStatus.RUNNING
                || status == NasInitializationStatus.PAUSING || status == NasInitializationStatus.PAUSED),
            latest && !securityOnly && (status == NasInitializationStatus.CANCELLED || status == NasInitializationStatus.FAILED || status == NasInitializationStatus.PAUSED),
            latest && (status == NasInitializationStatus.QUEUED || status == NasInitializationStatus.RUNNING)
                && NasInitializationPhase.valueOf(rs.getString("phase")).ordinal() <= NasInitializationPhase.VERIFY.ordinal(),
            latest && !securityOnly && status == NasInitializationStatus.FAILED,
            "/data-steward/assets/" + root.projectId());
    }

    void event(String handle, long version, String type, long actor) {
        int changed = jdbc.update("""
            INSERT INTO data_nas_initialization_events(run_handle,run_row_version,event_type,actor_id,details_json)
            SELECT run_handle,row_version,:type,:actor,JSON_OBJECT(
                'generation',generation,'status',status,'phase',phase,'observed',observed_count,
                'eligible',eligible_count,'objectified',objectified_count,'verified',verified_count,
                'excluded',excluded_count,'waiting',waiting_count,'problem',problem_count,
                'observedBytes',observed_bytes,'verifiedBytes',verified_bytes)
            FROM data_nas_initialization_runs WHERE run_handle=:handle AND row_version=:version
            """, Map.of("handle", handle, "version", version, "type", type, "actor", actor));
        if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
    }

    private static Root rootRow(ResultSet rs, int index) throws SQLException {
        return new Root(rs.getLong("project_id"), rs.getString("project_handle"), rs.getLong("mapping_id"), rs.getString("mapping_path_digest"),
            rs.getString("root_identity_digest"), rs.getString("rule_version"), rs.getLong("latest_generation"),
            rs.getLong("published_generation"), rs.getLong("row_version"));
    }

    static NasInitializationProgress progress(ResultSet rs) throws SQLException {
        return new NasInitializationProgress(rs.getLong("observed_count"), rs.getLong("eligible_count"),
            rs.getLong("objectified_count"), rs.getLong("verified_count"), rs.getLong("excluded_count"),
            rs.getLong("waiting_count"), "COMPLETE".equals(rs.getString("current_inventory_pass"))
                ? rs.getLong("current_problem_count") : rs.getLong("problem_count"),
            rs.getLong("observed_bytes"), rs.getLong("verified_bytes"),
            rs.getBoolean("inventory_complete"), nullableLong(rs, "total_file_count"),
            nullableLong(rs, "total_size_bytes"), nullableLong(rs, "transferred_bytes"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    record Root(long projectId, String handle, long mappingId, String mappingDigest, String identity, String rules,
                long latestGeneration, long publishedGeneration, long rowVersion) {
        NasInitializationRoot view() {
            return new NasInitializationRoot(handle, rowVersion, latestGeneration, publishedGeneration, rules);
        }
    }

    record StartedRun(NasInitializationRun run, boolean created) {}
    record RegisteredRoot(Root root, boolean created) {}

    NasInitializationRun pause(Root root, String handle, long expected, long actor) {
        var current = run(root, handle);
        requireLatest(root, current);
        if (current.status() == NasInitializationStatus.PAUSED) return current;
        if (current.rowVersion() != expected) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        if (!current.canPause()) throw conflict("NAS_INITIALIZATION_PAUSE_NOT_SAFE");
        int changed = jdbc.update("""
            UPDATE data_nas_initialization_runs SET status='PAUSED',lease_epoch=lease_epoch+1,
                lease_token_digest=NULL,lease_expires_at=NULL,worker_handle=NULL,row_version=row_version+1
            WHERE run_handle=:handle AND project_id=:project AND row_version=:expected
                AND status IN ('QUEUED','RUNNING') AND phase IN ('DISCOVER','INVENTORY','STABILIZE','RECONCILE','OBJECTIFY','VERIFY')
            """, Map.of("handle", handle, "project", root.projectId(), "expected", expected));
        if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        event(handle, expected + 1, "PAUSED", actor);
        return run(root, handle);
    }

    NasInitializationRun transition(Root root, String handle, long expected, boolean resume, long actor) {
        var current = run(root, handle);
        var target = resume ? NasInitializationStatus.QUEUED : NasInitializationStatus.CANCELLED;
        if (current.status() == target && (!resume || current.generation() == root.latestGeneration())) return current;
        requireLatest(root, current);
        if (current.rowVersion() != expected) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        if (resume && !current.canResume() && (current.status() == NasInitializationStatus.FAILED
            || current.status() == NasInitializationStatus.CANCELLED || current.status() == NasInitializationStatus.PAUSED))
            throw conflict("NAS_INITIALIZATION_SECURITY_BLOCKED");
        if (resume ? !current.canResume() : !current.canCancel()) throw conflict("NAS_INITIALIZATION_STATE_INVALID");
        var params = new MapSqlParameterSource("handle", handle).addValue("project", root.projectId())
            .addValue("expected", expected).addValue("status", target.name());
        if (resume && Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM data_nas_initialization_runs WHERE active_project_id=:project AND run_handle<>:handle)", params, Boolean.class))) {
            throw conflict("NAS_INITIALIZATION_PROJECT_BUSY");
        }
        int changed = jdbc.update("""
            UPDATE data_nas_initialization_runs SET status=:status,lease_epoch=lease_epoch+1,
                lease_token_digest=NULL,lease_expires_at=NULL,worker_handle=NULL,row_version=row_version+1
            WHERE run_handle=:handle AND project_id=:project AND row_version=:expected
            """, params);
        if (changed != 1) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
        event(handle, expected + 1, resume ? "RESUMED" : "CANCELLED", actor);
        return run(root, handle);
    }

    NasInitializationLease claim(Root root, String handle, long expected, String worker, int seconds, long actor) {
        new NasLegacyExecutionFence(jdbc).requireLegacyDrained(root.projectId());
        var current = run(root, handle);
        requireLatest(root, current);
        String token = UUID.randomUUID() + "-" + UUID.randomUUID();
        int changed = jdbc.update("""
            UPDATE data_nas_initialization_runs SET status='RUNNING',lease_epoch=lease_epoch+1,
                lease_token_digest=:token,lease_expires_at=TIMESTAMPADD(SECOND,:seconds,CURRENT_TIMESTAMP(6)),
                worker_handle=:worker,row_version=row_version+1
            WHERE run_handle=:handle AND project_id=:project AND row_version=:expected AND requested_by=:actor
              AND (status='QUEUED' OR (status='RUNNING' AND lease_expires_at <= CURRENT_TIMESTAMP(6)))
            """, new MapSqlParameterSource("handle", handle).addValue("project", root.projectId())
                .addValue("expected", expected).addValue("actor", actor).addValue("worker", worker)
                .addValue("seconds", seconds).addValue("token", NasInitializationApplicationService.digest(token)));
        if (changed != 1) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        long epoch = jdbc.queryForObject("SELECT lease_epoch FROM data_nas_initialization_runs WHERE run_handle=:handle",
            Map.of("handle", handle), Long.class);
        event(handle, expected + 1, "LEASE_ACQUIRED", actor);
        return new NasInitializationLease(root.handle(), handle, actor, epoch, expected + 1, token);
    }

    NasInitializationLease checkpoint(Root root, NasInitializationLease lease, NasInitializationPhase phase,
                                      NasInitializationProgress progress, String cursor) {
        new NasLegacyExecutionFence(jdbc).requireLegacyDrained(root.projectId());
        var current = run(root, lease.runHandle());
        requireLatest(root, current);
        var params = new MapSqlParameterSource("handle", lease.runHandle()).addValue("project", root.projectId())
            .addValue("epoch", lease.epoch()).addValue("expected", lease.rowVersion())
            .addValue("actor", lease.actorId()).addValue("token", NasInitializationApplicationService.digest(lease.token()));
        String predicate = """
            run_handle=:handle AND project_id=:project AND requested_by=:actor AND status='RUNNING'
            AND lease_epoch=:epoch AND lease_token_digest=:token AND row_version=:expected
            AND lease_expires_at > CURRENT_TIMESTAMP(6)
            """;
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM data_nas_initialization_runs WHERE "
            + predicate + ")", params, Boolean.class))) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        NasInitializationProgressPolicy.validate(current.phase(), current.progress(), phase, progress);
        params.addValue("phase", phase.name()).addValue("observed", progress.observed()).addValue("eligible", progress.eligible())
            .addValue("objectified", progress.objectified()).addValue("verified", progress.verified())
            .addValue("excluded", progress.excluded()).addValue("waiting", progress.waiting()).addValue("problem", progress.problem())
            .addValue("observedBytes", progress.observedBytes()).addValue("verifiedBytes", progress.verifiedBytes()).addValue("cursor", cursor)
            .addValue("inventoryComplete", progress.inventoryComplete()).addValue("totalFiles", progress.totalFiles())
            .addValue("totalBytes", progress.totalBytes()).addValue("transferredBytes", progress.transferredBytes());
        int changed = jdbc.update("""
            UPDATE data_nas_initialization_runs SET phase=:phase,observed_count=:observed,eligible_count=:eligible,
                objectified_count=:objectified,verified_count=:verified,excluded_count=:excluded,waiting_count=:waiting,
                problem_count=:problem,observed_bytes=:observedBytes,verified_bytes=:verifiedBytes,
                inventory_complete=:inventoryComplete,total_file_count=:totalFiles,total_size_bytes=:totalBytes,
                transferred_bytes=:transferredBytes,
                checkpoint_cursor=:cursor,lease_expires_at=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP(6)),
                row_version=row_version+1 WHERE
            """ + predicate, params);
        if (changed != 1) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        event(lease.runHandle(), lease.rowVersion() + 1, "CHECKPOINT", lease.actorId());
        return new NasInitializationLease(root.handle(), lease.runHandle(), lease.actorId(), lease.epoch(), lease.rowVersion() + 1, lease.token());
    }

    NasInitializationRun requireLease(Root root, NasInitializationLease lease) {
        new NasLegacyExecutionFence(jdbc).requireLegacyDrained(root.projectId());
        var current = run(root, lease.runHandle());
        requireLatest(root, current);
        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_initialization_runs
              WHERE run_handle=:handle AND project_id=:project AND requested_by=:actor
                AND status='RUNNING' AND lease_epoch=:epoch AND row_version=:version
                AND lease_token_digest=:token AND lease_expires_at>CURRENT_TIMESTAMP(6))
            """, new MapSqlParameterSource("handle", lease.runHandle()).addValue("project", root.projectId())
                .addValue("actor", lease.actorId()).addValue("epoch", lease.epoch()).addValue("version", lease.rowVersion())
                .addValue("token", NasInitializationApplicationService.digest(lease.token())), Boolean.class))) {
            throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        }
        return current;
    }

    java.util.List<SyncCandidate> dueCompleted(int cooldownSeconds, int limit) {
        if(cooldownSeconds<60 || limit<1 || limit>16) throw new IllegalArgumentException("Invalid synchronization bounds");
        return jdbc.query("""
            SELECT root.project_handle,root.row_version,run.run_handle,run.requested_by
            FROM data_nas_initialization_roots root
            JOIN data_nas_initialization_runs run ON run.project_id=root.project_id AND run.generation=root.latest_generation
            JOIN core_projects project ON project.id=root.project_id AND project.deleted=0 AND project.status='ACTIVE'
              AND COALESCE(project.asset_status,'ACTIVE')<>'ARCHIVED'
            JOIN data_asset_project_path_mappings mapping ON mapping.id=root.mapping_id AND mapping.project_id=root.project_id
              AND mapping.deleted=0 AND mapping.enabled=1 AND mapping.provider_code='NAS'
              AND SHA2(mapping.nas_path,256)=root.mapping_path_digest
            JOIN core_users actor ON actor.id=run.requested_by AND actor.deleted=0 AND actor.status='ACTIVE' AND actor.account_type='COMPANY'
            WHERE root.published_generation=root.latest_generation AND run.status='COMPLETED'
              AND run.updated_at<=TIMESTAMPADD(SECOND,-:cooldown,CURRENT_TIMESTAMP(6))
              AND NOT EXISTS(SELECT 1 FROM data_nas_initialization_runs active WHERE active.active_project_id=root.project_id)
              AND EXISTS(SELECT 1 FROM core_user_system_roles assignment JOIN core_system_roles role
                ON role.id=assignment.system_role_id AND role.deleted=0 AND role.code='SUPER_ADMIN'
                WHERE assignment.user_id=actor.id AND assignment.deleted=0)
            ORDER BY run.updated_at,root.project_id LIMIT :limit
            """,Map.of("cooldown",cooldownSeconds,"limit",limit),(rs,i)->new SyncCandidate(
                rs.getString(1),rs.getLong(2),rs.getString(3),rs.getLong(4)));
    }

    record SyncCandidate(String projectHandle,long rootVersion,String completedRun,long actor) {}

    java.util.List<Claimable> claimable() {
        return jdbc.query("""
            SELECT root.project_handle,run.run_handle,run.requested_by,run.row_version
            FROM data_nas_initialization_runs run
            JOIN data_nas_initialization_roots root ON root.project_id=run.project_id AND root.latest_generation=run.generation
            JOIN core_projects project ON project.id=run.project_id AND project.deleted=0 AND project.status='ACTIVE'
            JOIN core_users actor ON actor.id=run.requested_by AND actor.deleted=0 AND actor.status='ACTIVE'
            LEFT JOIN data_nas_intake_inventory inventory ON inventory.run_handle=run.run_handle
            WHERE (run.status='QUEUED' OR (run.status='RUNNING' AND run.lease_expires_at<=CURRENT_TIMESTAMP(6)))
              AND (run.next_poll_at IS NULL OR run.next_poll_at<=CURRENT_TIMESTAMP(6))
              AND (inventory.retry_after IS NULL OR inventory.retry_after<=CURRENT_TIMESTAMP(6))
              AND NOT %s
              AND EXISTS(SELECT 1 FROM core_user_system_roles assignment JOIN core_system_roles role
                  ON role.id=assignment.system_role_id AND role.deleted=0 AND role.code='SUPER_ADMIN'
                  WHERE assignment.user_id=run.requested_by AND assignment.deleted=0)
            ORDER BY run.updated_at,run.run_handle LIMIT 16
            """.formatted(NasLegacyExecutionFence.legacyBusySql("run.project_id")),Map.of(),(rs,i)->new Claimable(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getLong(4)));
    }

    void renew(NasInitializationLease lease) {
        int changed=jdbc.update("""
            UPDATE data_nas_initialization_runs SET lease_expires_at=TIMESTAMPADD(SECOND,120,CURRENT_TIMESTAMP(6))
            WHERE run_handle=:run AND status='RUNNING' AND row_version=:version AND lease_epoch=:epoch
              AND lease_token_digest=:token AND lease_expires_at>CURRENT_TIMESTAMP(6)
            """,new MapSqlParameterSource("run",lease.runHandle()).addValue("version",lease.rowVersion()).addValue("epoch",lease.epoch())
                .addValue("token",NasInitializationApplicationService.digest(lease.token())));
        if(changed!=1) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
    }

    void yield(NasInitializationLease lease) {
        int changed=jdbc.update("""
            UPDATE data_nas_initialization_runs SET status='QUEUED',lease_token_digest=NULL,lease_expires_at=NULL,
                worker_handle=NULL,row_version=row_version+1
            WHERE run_handle=:run AND status='RUNNING' AND row_version=:version AND lease_epoch=:epoch AND lease_token_digest=:token
            """,new MapSqlParameterSource("run",lease.runHandle()).addValue("version",lease.rowVersion()).addValue("epoch",lease.epoch())
                .addValue("token",NasInitializationApplicationService.digest(lease.token())));
        if(changed!=1) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        event(lease.runHandle(),lease.rowVersion()+1,"CHECKPOINT",lease.actorId());
    }

    void delay(NasInitializationLease lease,int seconds) {
        jdbc.update("UPDATE data_nas_initialization_runs SET next_poll_at=TIMESTAMPADD(SECOND,:seconds,CURRENT_TIMESTAMP(6)) WHERE run_handle=:run AND row_version=:version",
            Map.of("run",lease.runHandle(),"version",lease.rowVersion(),"seconds",seconds));
    }

    void resetIntakeRetries(String handle) {
        jdbc.update("""
            UPDATE data_nas_intake_entries entry JOIN data_nas_intake_inventory inventory
              ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
            SET entry.publication_state='REGISTERED',entry.effective_failures=0,entry.retry_after=NULL,entry.failure_code=NULL
            WHERE entry.run_handle=:run AND entry.file_id IS NOT NULL AND entry.publication_state IN ('FAILED','WAITING')
            """,Map.of("run",handle));
        jdbc.update("UPDATE data_nas_intake_inventory SET restart_count=0,retry_after=NULL WHERE run_handle=:run",Map.of("run",handle));
        jdbc.update("""
            UPDATE data_nas_initialization_runs SET next_poll_at=NULL,problem_count=(
              SELECT COUNT(*) FROM data_nas_intake_entries entry JOIN data_nas_intake_inventory inventory
                ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
              WHERE entry.run_handle=:run AND entry.entry_kind='FILE' AND entry.exclusion_reason IS NULL
                AND entry.publication_state IN ('FAILED','SECURITY_BLOCKED'))
            WHERE run_handle=:run
            """,Map.of("run",handle));
    }

    NasInitializationLease resetUnfrozenInventory(Root root,NasInitializationLease lease) {
        int changed=jdbc.update("""
            UPDATE data_nas_initialization_runs SET phase='INVENTORY',observed_count=0,eligible_count=0,excluded_count=0,
              observed_bytes=0,waiting_count=0,row_version=row_version+1
            WHERE run_handle=:run AND row_version=:version AND status='RUNNING' AND phase IN ('DISCOVER','INVENTORY')
              AND inventory_complete=0 AND verified_count=0 AND objectified_count=0
            """,Map.of("run",lease.runHandle(),"version",lease.rowVersion()));
        if(changed!=1) throw conflict("NAS_INTAKE_INVENTORY_ALREADY_FROZEN");
        event(lease.runHandle(),lease.rowVersion()+1,"CHECKPOINT",lease.actorId());
        return new NasInitializationLease(root.handle(),lease.runHandle(),lease.actorId(),lease.epoch(),lease.rowVersion()+1,lease.token());
    }

    void fail(NasInitializationLease lease) {
        int changed=jdbc.update("""
            UPDATE data_nas_initialization_runs SET status='FAILED',lease_epoch=lease_epoch+1,lease_token_digest=NULL,
                lease_expires_at=NULL,worker_handle=NULL,row_version=row_version+1
            WHERE run_handle=:run AND status='RUNNING' AND row_version=:version AND lease_epoch=:epoch AND lease_token_digest=:token
            """,new MapSqlParameterSource("run",lease.runHandle()).addValue("version",lease.rowVersion()).addValue("epoch",lease.epoch())
                .addValue("token",NasInitializationApplicationService.digest(lease.token())));
        if(changed!=1) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        event(lease.runHandle(),lease.rowVersion()+1,"CHECKPOINT",lease.actorId());
    }

    NasInitializationLease resetAfterSourceChange(Root root,NasInitializationLease lease) {
        int changed=jdbc.update("""
            UPDATE data_nas_initialization_runs SET phase='INVENTORY',observed_count=0,eligible_count=0,
                objectified_count=0,verified_count=0,excluded_count=0,waiting_count=0,problem_count=0,
                observed_bytes=0,verified_bytes=0,inventory_complete=0,total_file_count=NULL,total_size_bytes=NULL,
                transferred_bytes=NULL,next_poll_at=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)),row_version=row_version+1
            WHERE run_handle=:run AND project_id=:project AND generation=:generation AND requested_by=:actor
                AND status='RUNNING' AND phase='OBJECTIFY' AND row_version=:version AND lease_epoch=:epoch
                AND lease_token_digest=:token AND lease_expires_at>CURRENT_TIMESTAMP(6)
            """,new MapSqlParameterSource("run",lease.runHandle()).addValue("project",root.projectId())
                .addValue("generation",root.latestGeneration()).addValue("actor",lease.actorId())
                .addValue("version",lease.rowVersion()).addValue("epoch",lease.epoch())
                .addValue("token",NasInitializationApplicationService.digest(lease.token())));
        if(changed!=1)throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        event(lease.runHandle(),lease.rowVersion()+1,"CHECKPOINT",lease.actorId());
        return new NasInitializationLease(root.handle(),lease.runHandle(),lease.actorId(),lease.epoch(),lease.rowVersion()+1,lease.token());
    }

    long missingCursor(String run) {
        String cursor=jdbc.queryForObject("SELECT checkpoint_cursor FROM data_nas_initialization_runs WHERE run_handle=:run",
            Map.of("run",run),String.class);
        if(cursor==null || cursor.isEmpty())return 0;
        if(!cursor.matches("missing_[0-9]{1,19}"))throw conflict("NAS_INTAKE_CHECKPOINT_CORRUPT");
        try {return Long.parseLong(cursor.substring(8));}
        catch(NumberFormatException invalid){throw conflict("NAS_INTAKE_CHECKPOINT_CORRUPT");}
    }

    void finish(Root root,NasInitializationLease lease,String manifestDigest) {
        int changed=jdbc.update("""
            UPDATE data_nas_initialization_runs SET status='COMPLETED',phase='HEALTHY',directory_manifest_digest=:digest,
              lease_token_digest=NULL,lease_expires_at=NULL,worker_handle=NULL,row_version=row_version+1
            WHERE run_handle=:run AND row_version=:version AND status='RUNNING' AND phase='VERIFY'
              AND inventory_complete=1 AND verified_count=total_file_count AND verified_bytes=total_size_bytes AND problem_count=0
            """,Map.of("run",lease.runHandle(),"version",lease.rowVersion(),"digest",manifestDigest));
        if(changed!=1) throw conflict("NAS_INTAKE_NOT_VERIFIED");
        changed=jdbc.update("""
            UPDATE data_nas_initialization_roots SET published_generation=latest_generation,row_version=row_version+1
            WHERE project_id=:project AND latest_generation=:generation AND row_version=:version
            """,Map.of("project",root.projectId(),"generation",root.latestGeneration(),"version",root.rowVersion()));
        if(changed!=1) throw conflict("NAS_INITIALIZATION_GENERATION_STALE");
        event(lease.runHandle(),lease.rowVersion()+1,"CHECKPOINT",lease.actorId());
    }
    record Claimable(String projectHandle,String runHandle,long actor,long rowVersion) {}

    private void requireLatest(Root root, NasInitializationRun run) {
        if (run.generation() != root.latestGeneration() || root.publishedGeneration() >= run.generation()) {
            throw conflict("NAS_INITIALIZATION_GENERATION_STALE");
        }
        Boolean same = jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_initialization_runs WHERE run_handle=:handle
                AND root_identity_digest=:identity AND rule_version=:rules)
            """, Map.of("handle", run.runHandle(), "identity", root.identity(), "rules", root.rules()), Boolean.class);
        if (!Boolean.TRUE.equals(same)) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
    }

    static BusinessException conflict(String code) { return conflict(code, HttpStatus.CONFLICT); }
    static BusinessException conflict(String code, HttpStatus status) {
        if ("NAS_INITIALIZATION_SECURITY_BLOCKED".equals(code))
            return new BusinessException(code, "文件已被安全检测阻断，请先处理风险文件；本轮没有可恢复或重试的文件", status);
        return new BusinessException(code, "初始化任务或来源状态已变化，请刷新后重试", status);
    }
}
