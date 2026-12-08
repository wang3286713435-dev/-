package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryMacAuthority.*;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Coordinates Mac routing with the existing audited admissions and leases. */
final class JdbcBimLwMacRouteLedger implements BimLwV2TemporaryMacAuthority.Ledger {
    private final NamedParameterJdbcTemplate jdbc;
    private final BimLwMacRouteSettings settings;
    private final BimLwV2TemporaryPreviewProperties windows;
    private final BimLwV2TemporaryMacReadyReadback ready;

    JdbcBimLwMacRouteLedger(NamedParameterJdbcTemplate jdbc, BimLwMacRouteSettings settings,
        BimLwV2TemporaryPreviewProperties windows) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.windows = windows;
        this.ready = new BimLwV2TemporaryMacReadyReadback(jdbc);
    }

    record Assignment(long cohortId, long version, long auditId) { }

    // Retain ownership of a paused or removed route; callers may not fall back to a different worker.
    boolean assignedTo(long projectId) {
        if (projectId <= 0 || !settings.hasPointer()) return false;
        if (settings.auditedProjectPool() && jdbc.queryForList("""
            SELECT c.id FROM visualization_bim_lw_rollout_cohorts c
            JOIN core_projects project ON project.id=:projectId
            WHERE c.cohort_key=:cohortKey AND c.cohort_version=:epoch AND c.stage='GENERAL'
            """, routeParams(projectId), Long.class).size() == 1) return true;
        return jdbc.queryForList("""
            SELECT p.project_id
            """ + COHORT_FROM + " WHERE project.id=:projectId AND c.cohort_key=:cohortKey AND c.cohort_version=:epoch",
            routeParams(projectId), Long.class).size() == 1;
    }

    Optional<Assignment> audited(long projectId, boolean lock) {
        if (!settings.hasPointer()) return Optional.empty();
        var params = routeParams(projectId);
        var rows = jdbc.query(AUDITED_ROUTE + (lock ? " FOR SHARE OF c, p" : ""), params,
            (row, i) -> new Assignment(row.getLong("id"), row.getLong("cohort_version"), row.getLong("project_audit")));
        if (!rows.isEmpty() || !settings.auditedProjectPool()) return unique(rows);
        return unique(jdbc.query(GENERAL_UNREGISTERED + (lock ? " FOR SHARE OF c" : ""), params,
            (row, i) -> new Assignment(row.getLong("id"), row.getLong("cohort_version"), row.getLong("cohort_audit"))));
    }

    boolean recordProjectForAdmission(long projectId, long cohortId, String actor) {
        var params = routeParams(projectId).addValue("cohortId", cohortId);
        var explicit = jdbc.queryForList("""
            SELECT p.project_id FROM visualization_bim_lw_rollout_cohort_projects p
            WHERE p.cohort_id=:cohortId AND p.project_id=:projectId FOR SHARE
            """, params, Long.class);
        if (!explicit.isEmpty()) return audited(projectId, true)
            .filter(current -> current.cohortId() == cohortId).isPresent();
        if (!settings.auditedProjectPool()) return false;
        if (jdbc.queryForList("SELECT general.id FROM (" + GENERAL_UNREGISTERED + ") general WHERE general.id=:cohortId",
                params, Long.class).size() != 1) return false;
        params.addValue("actor", actor).addValue("reason", "Project recorded by GENERAL Mac admission")
            .addValue("event", UUID.randomUUID().toString());
        jdbc.update("""
            INSERT INTO visualization_bim_lw_rollout_cohort_projects
                (cohort_id,cohort_version,project_id,status,row_version,approved_by,approval_reason)
            VALUES (:cohortId,:epoch,:projectId,'ALLOWED',0,:actor,:reason)
            """, params);
        jdbc.update("""
            INSERT INTO visualization_bim_lw_rollout_decisions
                (event_id,idempotency_key,cohort_id,project_id,scope_type,decision_type,resulting_status,
                 resulting_row_version,actor_principal,reason)
            VALUES (:event,SHA2(CONCAT('mac-general-project:',:cohortId,':',:projectId),256),:cohortId,:projectId,
                'PROJECT','PROJECT_ALLOWED','ALLOWED',0,:actor,:reason)
            """, params);
        return true;
    }

    Optional<SourcePin> physical(Source selection) {
        if (selection == null || selection.checksum() == null || !selection.checksum().matches("[0-9a-f]{64}")
            || selection.projectId() <= 0 || selection.fileId() <= 0 || selection.revisionId() <= 0
            || selection.revisionObjectId() <= 0 || selection.objectVersionId() <= 0 || selection.sizeBytes() <= 0)
            return Optional.empty();
        var params = new MapSqlParameterSource("project", selection.projectId()).addValue("file", selection.fileId())
            .addValue("revision", selection.revisionId()).addValue("binding", selection.revisionObjectId())
            .addValue("version", selection.objectVersionId());
        return unique(jdbc.query("""
            SELECT storage.id, storage.exact_source_pin
            FROM data_file_resources f
            JOIN data_file_revision_objects b ON b.project_id=f.project_id AND b.file_id=f.id AND b.revision_id=f.current_revision_id
            JOIN data_file_object_versions v ON v.file_id=f.id AND v.id=b.object_version_id
            JOIN data_storage_objects storage ON storage.id=v.storage_object_id
            WHERE f.project_id=:project AND f.id=:file AND f.current_revision_id=:revision AND b.id=:binding
              AND b.object_version_id=:version AND b.current_read=1 AND b.retired_at IS NULL
              AND NULLIF(TRIM(storage.exact_source_pin),'') IS NOT NULL
            """, params, (row, i) -> new SourcePin(selection, row.getLong("id"), row.getString("exact_source_pin"))));
    }

    @Override public Optional<RouteGrant> lockAuditedMacRoute(SourcePin selected) {
        var runtime = settings.runtime();
        if (runtime.isEmpty()) return Optional.empty();
        long projectId = selected.source().projectId();
        return audited(projectId, true).flatMap(assignment -> physical(selected.source()).map(current ->
            new RouteGrant(current, runtime.get(), settings.cohortKey(), assignment.version(), assignment.auditId(),
                1, remoteDrained(projectId, true), settings.intakeEnabled(), settings.executionEnabled())));
    }

    BimLwV2TemporaryPreviewPolicy.Decision intakeStatus(long projectId) {
        if (!settings.executionEnabled() || !settings.intakeEnabled()) return BimLwV2TemporaryPreviewPolicy.Decision.PAUSED;
        return remoteDrained(projectId, false) ? BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED
            : BimLwV2TemporaryPreviewPolicy.Decision.WORKER_UNAVAILABLE;
    }

    private boolean remoteDrained(long projectId, boolean lock) {
        if (windows.isEnabled() && windows.getProjectId() == projectId) return false;
        var params = new MapSqlParameterSource("projectId", projectId).addValue("retainedNode",
            windows.getProjectId() == projectId ? windows.getNodeHandle() : null);
        // A stale heartbeat or an elapsed remote lease cannot prove that the competing worker drained.
        boolean activeNode = !jdbc.queryForList("""
            SELECT n.id FROM visualization_bim_worker_nodes n
            WHERE n.node_kind='WINDOWS_ONE_STOP' AND n.status='ACTIVE'
              AND (n.node_handle=:retainedNode OR EXISTS (
                SELECT 1 FROM visualization_bim_worker_attempt_bindings h WHERE h.project_id=:projectId AND h.node_id=n.id))
            LIMIT 1
            """ + (lock ? " FOR SHARE OF n" : ""), params, Long.class).isEmpty();
        if (activeNode) return false;
        return jdbc.queryForList("""
            SELECT b.id FROM visualization_bim_worker_attempt_bindings b
            JOIN visualization_bim_lw_attempts a ON a.id=b.attempt_id AND a.job_id=b.job_id
            WHERE b.project_id=:projectId AND (b.state='ACTIVE' OR a.active_job_id IS NOT NULL)
            LIMIT 1
            """ + (lock ? " FOR SHARE OF b, a" : ""), params, Long.class).isEmpty();
    }

    boolean ownsJob(long projectId, long jobId) {
        if (projectId <= 0 || jobId <= 0 || settings.runtime().isEmpty()) return false;
        return jdbc.queryForList("SELECT job.id " + JOB_FROM + """
             WHERE job.id=:jobId AND job.project_id=:projectId
               AND job.priority_class='MANUAL_HIGH' AND job.request_origin='MANUAL'
               AND job.desired_worker_build_id=:build AND job.desired_converter_version=:converter
               AND job.desired_config_hash=:config AND c.cohort_key=:cohortKey AND c.cohort_version=:epoch
            """, jobParams(jobId).addValue("projectId", projectId), Long.class).size() == 1;
    }

    Optional<JobPin> findJob(long jobId) {
        if (jobId <= 0 || settings.runtime().isEmpty()) return Optional.empty();
        return unique(jdbc.query(JOB_SQL, jobParams(jobId), (row, i) -> job(row)));
    }

    Optional<JobPin> retryCandidate(long jobId, boolean locking) {
        if (jobId <= 0 || settings.runtime().isEmpty()) return Optional.empty();
        var params = jobParams(jobId).addValue("cleanupNode", settings.cleanupNodeIdHash())
            .addValue("maxAttempts", com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryRequeuePort.MAX_ATTEMPTS);
        return unique(jdbc.query(JOB_AUTHORIZED_SOURCE + """
            AND job.status='RETRYABLE_FAILED'
            AND NOT EXISTS (SELECT 1 FROM visualization_bim_lw_attempts live WHERE live.active_job_id=job.id)
            AND EXISTS (
                SELECT 1 FROM visualization_bim_lw_attempts a
                JOIN visualization_bim_lw_local_attempt_cleanup lc ON lc.job_id=a.job_id AND lc.attempt_id=a.id
                  AND lc.attempt_lease_epoch=a.lease_epoch AND lc.cleanup_node_id_hash=:cleanupNode
                WHERE a.job_id=job.id AND a.attempt_no=(SELECT MAX(n.attempt_no) FROM visualization_bim_lw_attempts n WHERE n.job_id=job.id)
                  AND a.status='RETRYABLE_FAILED' AND a.finished_at IS NOT NULL AND a.attempt_no<:maxAttempts
                  AND a.lease_owner IS NULL AND a.lease_expires_at IS NULL AND a.active_job_id IS NULL
                  AND a.worker_build_id=job.desired_worker_build_id AND a.converter_version=job.desired_converter_version
                  AND a.config_digest=job.desired_config_hash
                  AND NOT EXISTS (SELECT 1 FROM visualization_bim_worker_attempt_bindings r WHERE r.attempt_id=a.id)
            )
            """ + (locking ? " FOR UPDATE OF job, ad, c" : ""), params, (row, i) -> job(row)));
    }

    @Override public Optional<JobRow> lockJob(long jobId) {
        if (jobId <= 0 || settings.runtime().isEmpty()) return Optional.empty();
        return unique(jdbc.query(JOB_SQL + " AND job.status IN ('PENDING','RUNNING') FOR SHARE OF job, ad, c",
            jobParams(jobId), (row, i) -> new JobRow(job(row), JobState.valueOf(row.getString("status")))));
    }

    @Override public Optional<LocalBinding> lockLiveLocalAttempt(long attemptId) {
        if (attemptId <= 0 || settings.runtime().isEmpty()) return Optional.empty();
        var params = new MapSqlParameterSource("attemptId", attemptId).addValue("leaseOwner", settings.leaseOwner())
            .addValue("cleanupNode", settings.cleanupNodeIdHash());
        var rows = jdbc.query("""
            SELECT a.id, a.job_id, a.lease_epoch, SHA2(a.fencing_token,256) AS fence_digest
            FROM visualization_bim_lw_attempts a
            JOIN visualization_bim_lw_jobs j ON j.id=a.job_id AND j.status='RUNNING'
              AND a.worker_build_id=j.desired_worker_build_id AND a.converter_version=j.desired_converter_version
              AND a.config_digest=j.desired_config_hash
            LEFT JOIN visualization_bim_worker_attempt_bindings rb ON rb.attempt_id=a.id
            LEFT JOIN visualization_bim_lw_local_attempt_cleanup lc ON lc.attempt_id=a.id
            WHERE a.id=:attemptId AND a.active_job_id=a.job_id AND a.status IN ('RUNNING','VALIDATING','PUBLISHING')
              AND BINARY a.lease_owner=BINARY :leaseOwner AND a.lease_epoch>0 AND a.lease_expires_at>UTC_TIMESTAMP(6)
              AND rb.id IS NULL
              AND (lc.attempt_id IS NULL OR (lc.job_id=a.job_id AND lc.attempt_lease_epoch=a.lease_epoch
                AND lc.cleanup_node_id_hash=:cleanupNode AND lc.state='PENDING'))
            FOR SHARE OF a
            """, params, (row, i) -> new Lease(row.getLong("job_id"), row.getLong("id"), row.getLong("lease_epoch"),
                row.getString("fence_digest")));
        return unique(rows).flatMap(l -> lockJob(l.jobId()).filter(j -> j.state()==JobState.RUNNING)
            .map(j -> new LocalBinding(j.job(), l.id(), l.epoch(), l.fence())));
    }

    @Override public Optional<CommittedReady> readCommittedReady(JobPin expected, long pointerId) {
        return ready.read(expected, pointerId, settings.cleanupNodeIdHash(), settings.auditedProjectPool());
    }

    private JobPin job(ResultSet row) throws SQLException {
        var source = new Source(row.getLong("project_id"), row.getLong("file_id"), row.getLong("revision_id"),
            row.getLong("source_revision_object_id"), row.getLong("source_object_version_id"),
            row.getString("source_checksum"), row.getLong("source_size_bytes"));
        var pinned = new SourcePin(source, row.getLong("source_storage_object_id"), row.getString("source_physical_object_version_id"));
        var runtime = new RuntimePin(row.getString("desired_worker_build_id"), row.getString("desired_converter_version"),
            row.getString("desired_config_hash"));
        return new JobPin(row.getLong("id"), row.getLong("model_id"), row.getLong("requested_by_user_id"), pinned,
            runtime, row.getLong("cohort_version"), row.getLong("target_generation"), row.getString("cohort_key"));
    }

    private MapSqlParameterSource routeParams(long projectId) {
        return new MapSqlParameterSource("projectId", projectId).addValue("cohortKey", settings.cohortKey())
            .addValue("epoch", settings.cohortVersion()).addValue("pool", settings.auditedProjectPool());
    }
    private MapSqlParameterSource jobParams(long jobId) {
        return new MapSqlParameterSource("jobId", jobId).addValue("cohortKey", settings.cohortKey())
            .addValue("epoch", settings.cohortVersion()).addValue("build", settings.workerBuildId())
            .addValue("converter", settings.converterVersion()).addValue("config", settings.configDigest())
            .addValue("pool", settings.auditedProjectPool());
    }
    private static <T> Optional<T> unique(List<T> rows) {
        return rows.size() == 1 ? Optional.of(rows.get(0)) : Optional.empty();
    }
    private record Lease(long jobId, long id, long epoch, String fence) { }

    private static final String COHORT_FROM = """
        FROM visualization_bim_lw_rollout_cohorts c
        JOIN visualization_bim_lw_rollout_cohort_projects p ON p.cohort_id=c.id AND p.cohort_version=c.cohort_version
        JOIN core_projects project ON project.id=p.project_id
          AND (project.asset_source='TEMPORARY' OR (:pool AND
               (project.asset_source='NAS_INITIALIZATION' OR c.stage='GENERAL')))
        """;
    private static final String AUDITED_ROUTE = "SELECT c.id, c.cohort_version, pd.id AS project_audit " + COHORT_FROM + """
        JOIN visualization_bim_lw_rollout_decisions cd ON cd.id=(
            SELECT MAX(d.id) FROM visualization_bim_lw_rollout_decisions d
            WHERE d.cohort_id=c.id AND d.scope_type='COHORT' AND d.project_id IS NULL AND d.admission_id IS NULL)
        JOIN visualization_bim_lw_rollout_decisions pd ON pd.id=(
            SELECT MAX(d.id) FROM visualization_bim_lw_rollout_decisions d
            WHERE d.cohort_id=c.id AND d.scope_type='PROJECT' AND d.project_id=p.project_id AND d.admission_id IS NULL)
        WHERE project.id=:projectId AND project.deleted=0 AND project.status='ACTIVE' AND project.asset_status='ACTIVE'
          AND c.cohort_key=:cohortKey AND c.cohort_version=:epoch AND c.status='APPROVED' AND p.status='ALLOWED'
          AND cd.decision_type IN ('COHORT_APPROVED','COHORT_RESUMED') AND cd.resulting_status=c.status
          AND cd.resulting_row_version=c.row_version AND pd.decision_type='PROJECT_ALLOWED'
          AND pd.resulting_status=p.status AND pd.resulting_row_version=p.row_version
        """;
    private static final String GENERAL_UNREGISTERED = """
        SELECT c.id,c.cohort_version,cd.id AS cohort_audit
        FROM visualization_bim_lw_rollout_cohorts c JOIN core_projects pr ON pr.id=:projectId
        JOIN visualization_bim_lw_rollout_decisions cd ON cd.id=(
            SELECT MAX(d.id) FROM visualization_bim_lw_rollout_decisions d
            WHERE d.cohort_id=c.id AND d.scope_type='COHORT' AND d.project_id IS NULL AND d.admission_id IS NULL)
        WHERE c.cohort_key=:cohortKey AND c.cohort_version=:epoch AND c.stage='GENERAL' AND c.status='APPROVED'
          AND pr.deleted=0 AND pr.status='ACTIVE' AND pr.asset_status='ACTIVE'
          AND cd.decision_type IN ('COHORT_APPROVED','COHORT_RESUMED') AND cd.resulting_status=c.status
          AND cd.resulting_row_version=c.row_version
          AND NOT EXISTS (SELECT 1 FROM visualization_bim_lw_rollout_cohort_projects p
              WHERE p.cohort_id=c.id AND p.project_id=pr.id)
          AND NOT EXISTS (SELECT 1 FROM visualization_bim_lw_rollout_decisions d
              WHERE d.cohort_id=c.id AND d.scope_type='PROJECT' AND d.project_id=pr.id)
        """;
    private static final String JOB_FROM = """
        FROM visualization_bim_lw_jobs job
        JOIN visualization_bim_lw_rollout_admissions ad ON ad.job_id=job.id AND ad.project_id=job.project_id
          AND ad.model_id=job.model_id AND ad.file_id=job.file_id AND ad.revision_id=job.revision_id
          AND ad.source_revision_object_id=job.source_revision_object_id AND ad.source_object_version_id=job.source_object_version_id
          AND ad.desired_profile=job.desired_profile AND ad.package_schema_version=job.package_schema_version
          AND ad.desired_worker_build_id=job.desired_worker_build_id AND ad.desired_converter_version=job.desired_converter_version
          AND ad.desired_config_hash=job.desired_config_hash AND ad.target_generation=job.target_generation
        JOIN visualization_bim_lw_rollout_cohorts c ON c.id=ad.cohort_id AND c.cohort_version=ad.cohort_version
        JOIN core_projects pr ON pr.id=job.project_id
          AND (pr.asset_source='TEMPORARY' OR (:pool AND (pr.asset_source='NAS_INITIALIZATION' OR c.stage='GENERAL')))
        """;
    private static final String JOB_AUTHORIZED_SOURCE = """
        SELECT job.id, job.status, job.project_id, job.model_id, job.file_id, job.revision_id, job.requested_by_user_id,
               job.source_revision_object_id, job.source_object_version_id, job.source_storage_object_id,
               job.source_physical_object_version_id, job.source_checksum, job.source_size_bytes, job.target_generation,
               job.desired_worker_build_id, job.desired_converter_version, job.desired_config_hash, c.cohort_key, c.cohort_version
        """ + JOB_FROM + """
        JOIN data_model_integrations model ON model.id=job.model_id AND model.model_file_id=job.file_id
          AND model.project_id=job.project_id AND model.published_revision_id=job.revision_id
          AND model.status='PUBLISHED' AND model.deleted=0 AND model.delete_token=0 AND model.archived_at IS NULL
        JOIN visualization_bim_lw_rollout_decisions decision ON decision.id=(
            SELECT MAX(d.id) FROM visualization_bim_lw_rollout_decisions d WHERE d.cohort_id=c.id
              AND d.admission_id=ad.id AND d.project_id=job.project_id AND d.scope_type='ADMISSION')
        WHERE job.id=:jobId
          AND ad.status='APPROVED' AND decision.decision_type IN ('ADMISSION_APPROVED','ADMISSION_RESUMED')
          AND decision.resulting_status=ad.status AND decision.resulting_row_version=ad.row_version
          AND job.priority_class='MANUAL_HIGH' AND job.request_origin='MANUAL' AND job.requested_by_user_id>0
          AND job.desired_profile='BIM_VIEW' AND job.source_storage_object_id>0 AND job.source_size_bytes>0
          AND NULLIF(TRIM(job.source_physical_object_version_id),'') IS NOT NULL
          AND job.id=(SELECT latest.id FROM visualization_bim_lw_jobs latest WHERE latest.project_id=job.project_id
            AND latest.model_id=job.model_id AND latest.revision_id=job.revision_id AND latest.desired_profile=job.desired_profile
            AND latest.source_object_version_id=job.source_object_version_id ORDER BY latest.target_generation DESC, latest.id DESC LIMIT 1)
        """;
    private static final String JOB_SQL = JOB_AUTHORIZED_SOURCE + """
          AND c.cohort_key=:cohortKey AND c.cohort_version=:epoch
          AND job.desired_worker_build_id=:build AND job.desired_converter_version=:converter AND job.desired_config_hash=:config
        """;
}
