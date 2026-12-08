package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import java.util.Objects;
import java.util.Optional;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Read-only selection. The ordinary claim transaction remains the authority. */
public final class BimLwMacPendingWorkRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final BimLwMacManualRoute route;
    private final Scope scope;

    public BimLwMacPendingWorkRepository(NamedParameterJdbcTemplate jdbc, BimLwMacManualRoute route, Scope scope) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.route = Objects.requireNonNull(route);
        this.scope = Objects.requireNonNull(scope);
    }

    public Optional<PendingWork> next() {
        if (!scope.auditedProjectPool() && !route.assignedTo(scope.projectId())) return Optional.empty();
        LocalDateTime after = LocalDateTime.of(1970, 1, 2, 0, 0);
        long afterId = 0;
        while (true) {
            var batch = candidates(after, afterId);
            for (Candidate candidate : batch) {
                if (route.queuedForPickup(candidate.work().identity().jobId())) return Optional.of(candidate.work());
                after = candidate.queuedAt();
                afterId = candidate.work().identity().jobId();
            }
            if (batch.size() < 16) return Optional.empty();
        }
    }

    private java.util.List<Candidate> candidates(LocalDateTime after, long afterId) {
        return jdbc.query("""
            SELECT j.id, j.project_id, j.model_id, j.file_id, j.revision_id, j.source_revision_object_id,
                   j.source_object_version_id, j.source_storage_object_id, j.source_physical_object_version_id,
                   j.source_checksum, j.source_size_bytes, j.target_generation,
                   c.id AS cohort_id, c.cohort_version, c.row_version AS cohort_rv,
                   p.row_version AS project_rv, a.id AS admission_id, a.row_version AS admission_rv,
                   COALESCE(j.first_queued_at,CAST('1970-01-02 00:00:00' AS DATETIME)) AS queue_at
            FROM visualization_bim_lw_jobs j
            JOIN core_projects project ON project.id=j.project_id
                 AND project.status='ACTIVE' AND project.asset_status='ACTIVE' AND project.deleted=0
            JOIN visualization_bim_lw_rollout_admissions a ON a.job_id=j.id AND a.project_id=j.project_id
                 AND a.model_id=j.model_id AND a.file_id=j.file_id AND a.revision_id=j.revision_id
                 AND a.source_revision_object_id=j.source_revision_object_id
                 AND a.source_object_version_id=j.source_object_version_id
                 AND a.target_generation=j.target_generation AND a.desired_profile=j.desired_profile
                 AND a.package_schema_version=j.package_schema_version
                 AND a.desired_worker_build_id=j.desired_worker_build_id
                 AND a.desired_converter_version=j.desired_converter_version
                 AND a.desired_config_hash=j.desired_config_hash AND a.status='APPROVED'
            JOIN visualization_bim_lw_rollout_cohorts c ON c.id=a.cohort_id
                 AND c.cohort_version=a.cohort_version AND c.status='APPROVED'
            JOIN visualization_bim_lw_rollout_cohort_projects p ON p.cohort_id=c.id
                 AND p.cohort_version=c.cohort_version AND p.project_id=j.project_id AND p.status='ALLOWED'
            JOIN data_file_resources f ON f.id=j.file_id AND f.project_id=j.project_id
                 AND f.current_revision_id=j.revision_id AND f.deleted=0
            JOIN data_file_revision_objects b ON b.id=j.source_revision_object_id AND b.file_id=f.id
                 AND b.project_id=j.project_id AND b.revision_id=f.current_revision_id
                 AND b.object_version_id=j.source_object_version_id AND b.current_read=1 AND b.retired_at IS NULL
            JOIN visualization_bim_lw_rollout_decisions cd ON cd.id=(
                SELECT MAX(d.id) FROM visualization_bim_lw_rollout_decisions d WHERE d.cohort_id=c.id
                 AND d.scope_type='COHORT' AND d.project_id IS NULL AND d.admission_id IS NULL)
            JOIN visualization_bim_lw_rollout_decisions pd ON pd.id=(
                SELECT MAX(d.id) FROM visualization_bim_lw_rollout_decisions d WHERE d.cohort_id=c.id
                 AND d.scope_type='PROJECT' AND d.project_id=j.project_id AND d.admission_id IS NULL)
            WHERE (:pool OR j.project_id=:projectId) AND j.status='PENDING' AND j.priority_class='MANUAL_HIGH'
                AND (project.asset_source='TEMPORARY' OR (:pool AND
                     (project.asset_source='NAS_INITIALIZATION' OR c.stage='GENERAL')))
                AND cd.decision_type IN ('COHORT_APPROVED','COHORT_RESUMED') AND cd.resulting_status=c.status
                AND cd.resulting_row_version=c.row_version AND pd.decision_type='PROJECT_ALLOWED'
                AND pd.resulting_status=p.status AND pd.resulting_row_version=p.row_version
                AND j.request_origin='MANUAL' AND j.requested_by_user_id IS NOT NULL
                AND j.desired_profile='BIM_VIEW' AND j.package_schema_version=:schema
                AND j.desired_worker_build_id=:workerBuild AND j.desired_converter_version=:converter
                AND j.desired_config_hash=:configDigest AND j.source_mime_type='application/ifc'
                AND c.cohort_key=:cohortKey AND c.cohort_version=:cohortVersion
                AND j.source_storage_object_id IS NOT NULL AND j.source_physical_object_version_id <> ''
                AND NOT EXISTS (SELECT 1 FROM visualization_bim_lw_attempts active
                    WHERE active.job_id=j.id AND active.active_job_id IS NOT NULL)
                AND (COALESCE(j.first_queued_at,CAST('1970-01-02 00:00:00' AS DATETIME)),j.id) > (:after,:afterId)
            ORDER BY queue_at, j.id
            LIMIT 16
            """, new MapSqlParameterSource("projectId", scope.projectId())
                .addValue("pool", scope.auditedProjectPool())
                .addValue("schema", BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION)
                .addValue("workerBuild", scope.workerBuildId()).addValue("converter", scope.converterVersion())
                .addValue("configDigest", scope.configDigest()).addValue("cohortKey", scope.cohortKey())
                .addValue("cohortVersion", scope.cohortVersion()).addValue("after", after)
                .addValue("afterId", afterId), (row, index) -> new Candidate(new PendingWork(
                    new ExactPendingIdentity(row.getLong("id"), row.getLong("project_id"), row.getLong("model_id"),
                        row.getLong("file_id"), row.getLong("revision_id"), row.getLong("source_revision_object_id"),
                        row.getLong("source_object_version_id"), row.getLong("source_storage_object_id"),
                        row.getString("source_physical_object_version_id"), row.getString("source_checksum"),
                        row.getLong("source_size_bytes"), row.getLong("target_generation")),
                    new AdmissionFence(row.getLong("cohort_id"), row.getLong("cohort_version"), row.getLong("cohort_rv"),
                        row.getLong("project_rv"), row.getLong("admission_id"), row.getLong("admission_rv"))
                ),row.getObject("queue_at",LocalDateTime.class)));
    }

    private record Candidate(PendingWork work, LocalDateTime queuedAt) { }

    public record Scope(long projectId, String cohortKey, long cohortVersion, String workerBuildId,
                        String converterVersion, String configDigest, boolean auditedProjectPool) {
        public Scope(long projectId, String cohortKey, long cohortVersion, String workerBuildId,
                String converterVersion, String configDigest) {
            this(projectId, cohortKey, cohortVersion, workerBuildId, converterVersion, configDigest, false);
        }

        public boolean acceptsProject(long candidateProject) {
            return candidateProject > 0 && (auditedProjectPool || candidateProject == projectId);
        }

        public Scope {
            if ((!auditedProjectPool && projectId <= 0) || projectId < 0 ||
                cohortVersion <= 0 || cohortKey == null || !cohortKey.matches("[0-9a-f]{64}")
                || workerBuildId == null || !workerBuildId.matches("sha256:[0-9a-f]{64}")
                || converterVersion == null || !converterVersion.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
                || configDigest == null || !configDigest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("BIM-LW Mac worker scope is invalid");
            }
        }
    }

    public record PendingWork(ExactPendingIdentity identity, AdmissionFence fence) { }
}
