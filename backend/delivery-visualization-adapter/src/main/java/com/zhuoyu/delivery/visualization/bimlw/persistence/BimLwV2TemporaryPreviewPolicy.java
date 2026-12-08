package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.annotation.Transactional;

/** Legacy Windows authorization remains TEMP-only. The audited Mac pool has a separate ordinary workspace gate. */
@Component
public class BimLwV2TemporaryPreviewPolicy {

    private static final Set<String> REQUIRED_ACTIONS = Set.of(
        "CORE_PROJECT_SWITCH", "COLLAB:ENTER:PROJECT", "BIM:VIEW:PROJECT",
        "BIM:VIEW_LIGHTWEIGHT:PROJECT", "DATA_STEWARD_MODEL_READ",
        "DATA_STEWARD_FILE_READ", "FILE:VIEW:PROJECT", "FILE:LIST:PROJECT",
        "VISUALIZATION_LIGHTWEIGHT_REQUEST"
    );

    private final BimLwV2TemporaryPreviewProperties properties;
    private final NamedParameterJdbcTemplate jdbc;
    private final PermissionRepository permissions;
    private final SystemRoleApplicationService roles;
    private final JdbcAuthorizationMutationLockRepository locks;
    private final AuthorizationGateway authorization;
    private final boolean auditedProjectPool;

    @Autowired
    public BimLwV2TemporaryPreviewPolicy(
        BimLwV2TemporaryPreviewProperties properties,
        NamedParameterJdbcTemplate jdbc,
        PermissionRepository permissions,
        SystemRoleApplicationService roles,
        JdbcAuthorizationMutationLockRepository locks,
        AuthorizationGateway authorization,
        @Value("${delivery.bim-lw.mac-manual-route.audited-project-pool:false}") boolean auditedProjectPool
    ) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.roles = roles;
        this.locks = locks;
        this.authorization = authorization;
        this.auditedProjectPool = auditedProjectPool;
    }

    public BimLwV2TemporaryPreviewPolicy(BimLwV2TemporaryPreviewProperties properties, NamedParameterJdbcTemplate jdbc,
            PermissionRepository permissions, SystemRoleApplicationService roles,
            JdbcAuthorizationMutationLockRepository locks) {
        this(properties, jdbc, permissions, roles, locks, null, false);
    }

    public Decision assess(long userId, Source source, boolean locking) {
        if (!properties.isEnabled()) return Decision.PAUSED;
        return assessPinned(userId, source, properties.scope(), locking, true);
    }

    public Optional<BimLwV2TemporaryPreviewProperties.Scope> intakeScope() {
        return properties.isEnabled() ? Optional.of(properties.scope()) : Optional.empty();
    }

    public boolean matchesRuntime(long projectId, String workerBuildId,
        String converterVersion, String configDigest) {
        try {
            var scope = properties.pinnedScope();
            return scope.projectId() == projectId && scope.workerBuildId().equals(workerBuildId)
                && scope.converterVersion().equals(converterVersion)
                && scope.configDigest().equals(configDigest);
        } catch (IllegalStateException missingPins) {
            return false;
        }
    }

    public boolean isTemporaryProject(long projectId) {
        return one("SELECT id FROM core_projects WHERE id=:projectId AND asset_source='TEMPORARY'",
            new MapSqlParameterSource("projectId", projectId), false);
    }

    @Transactional(readOnly = true)
    public Decision assessRemoteJob(long jobId, String authenticatedNodeHandle) {
        return assessJob(jobId, authenticatedNodeHandle, false, false);
    }

    public void lockClaimScope(String authenticatedNodeHandle) {
        if (!properties.isEnabled()) return;
        var scope = properties.scope();
        if (!scope.nodeHandle().equals(authenticatedNodeHandle)) return;
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Temporary claim scope requires its caller transaction");
        if (lockWorkspace(scope.projectId(), new MapSqlParameterSource("projectId", scope.projectId())) != Decision.ALLOWED) {
            throw new SecurityException("Temporary claim workspace is unavailable");
        }
    }

    public Decision assessJob(long jobId, String authenticatedNodeHandle, boolean newIntake, boolean locking) {
        if (newIntake && !properties.isEnabled()) return Decision.PAUSED;
        BimLwV2TemporaryPreviewProperties.Scope scope;
        try { scope = properties.pinnedScope(); }
        catch (IllegalStateException missingPins) { return Decision.PAUSED; }
        if (!scope.nodeHandle().equals(authenticatedNodeHandle)) return Decision.FORBIDDEN;
        var parameters = new MapSqlParameterSource("jobId", jobId).addValue("cohortKey", scope.cohortKey());
        String sql = """
            SELECT job.requested_by_user_id, job.project_id, job.file_id, job.revision_id,
                   job.source_revision_object_id, job.source_object_version_id,
                   job.source_checksum, job.source_size_bytes, job.desired_worker_build_id,
                   job.desired_converter_version, job.desired_config_hash
            FROM visualization_bim_lw_jobs job
            JOIN data_model_integrations model ON model.id=job.model_id
              AND model.project_id=job.project_id AND model.model_file_id=job.file_id
              AND model.published_revision_id=job.revision_id
            JOIN visualization_bim_lw_rollout_admissions admission ON admission.job_id=job.id
              AND admission.project_id=job.project_id AND admission.model_id=job.model_id
              AND admission.file_id=job.file_id AND admission.revision_id=job.revision_id
              AND admission.source_revision_object_id=job.source_revision_object_id
              AND admission.source_object_version_id=job.source_object_version_id
              AND admission.desired_profile=job.desired_profile
              AND admission.package_schema_version=job.package_schema_version
              AND admission.desired_worker_build_id=job.desired_worker_build_id
              AND admission.desired_converter_version=job.desired_converter_version
              AND admission.desired_config_hash=job.desired_config_hash
              AND admission.target_generation=job.target_generation AND admission.status='APPROVED'
            JOIN visualization_bim_lw_rollout_cohorts cohort ON cohort.id=admission.cohort_id
              AND cohort.cohort_version=admission.cohort_version AND cohort.cohort_key=:cohortKey
              AND cohort.status='APPROVED'
            WHERE job.id=:jobId AND job.priority_class='MANUAL_HIGH' AND job.request_origin='MANUAL'
              AND job.requested_by_user_id IS NOT NULL AND job.requested_by_user_id>0
              AND model.deleted=0 AND model.delete_token=0 AND model.archived_at IS NULL
            """ + (newIntake ? " AND job.status='PENDING'" : " AND job.status='RUNNING'");
        org.springframework.jdbc.core.RowMapper<JobAuthority> mapper = (row, ignored) -> new JobAuthority(
                row.getLong("requested_by_user_id"), new Source(row.getLong("project_id"),
                    row.getLong("file_id"), row.getLong("revision_id"), row.getLong("source_revision_object_id"),
                    row.getLong("source_object_version_id"), row.getString("source_checksum"),
                    row.getLong("source_size_bytes")), row.getString("desired_worker_build_id"),
                row.getString("desired_converter_version"), row.getString("desired_config_hash"));
        List<JobAuthority> rows = jdbc.query(sql, parameters, mapper);
        if (rows.size()!=1) return Decision.SOURCE_CHANGED;
        JobAuthority job = rows.get(0);
        if (!matchesRuntime(job.source().projectId(), job.workerBuildId(), job.converterVersion(), job.configDigest())) {
            return Decision.SOURCE_CHANGED;
        }
        Decision decision = newIntake ? assessClaim(job.userId(), job.source(), authenticatedNodeHandle, locking)
            : assessInFlight(job.userId(), job.source(), authenticatedNodeHandle, locking);
        // Acquire authority/source locks before the final job lock, matching canonical publication order.
        if (decision == Decision.ALLOWED && locking
            && !rows.equals(jdbc.query(sql + " FOR SHARE", parameters, mapper))) return Decision.SOURCE_CHANGED;
        return decision;
    }

    public Decision assessAttempt(long jobId, long attemptId, boolean locking) {
        return assessAttempt(jobId, attemptId, locking, true);
    }

    Decision assessOutcomeUnknownAttempt(long jobId, long attemptId, boolean locking) {
        return assessAttempt(jobId, attemptId, locking, false);
    }

    private Decision assessAttempt(long jobId, long attemptId, boolean locking, boolean liveLease) {
        String sql = """
            SELECT node.node_handle FROM visualization_bim_worker_attempt_bindings binding
            JOIN visualization_bim_worker_nodes node ON node.id=binding.node_id
            JOIN visualization_bim_lw_attempts attempt ON attempt.id=binding.attempt_id
              AND attempt.job_id=binding.job_id AND attempt.lease_epoch=binding.attempt_lease_epoch
              AND attempt.lease_owner=binding.lease_owner AND SHA2(attempt.fencing_token,256)=binding.fencing_token_digest
              AND attempt.lease_expires_at=binding.lease_expires_at
            WHERE binding.job_id=:jobId AND binding.attempt_id=:attemptId
              AND binding.state='ACTIVE' AND binding.revoked_at IS NULL
            """ + (liveLease ? " AND binding.lease_expires_at>UTC_TIMESTAMP(6)" : "");
        var parameters = new MapSqlParameterSource("jobId", jobId).addValue("attemptId", attemptId);
        List<String> nodes = jdbc.queryForList(sql, parameters, String.class);
        if (nodes.size()!=1) return Decision.FORBIDDEN;
        Decision decision = assessJob(jobId, nodes.get(0), false, locking);
        if (decision == Decision.ALLOWED && locking
            && !nodes.equals(jdbc.queryForList(sql + " FOR SHARE OF binding, node, attempt", parameters, String.class))) return Decision.FORBIDDEN;
        return decision;
    }

    record JobAuthority(long userId, Source source, String workerBuildId, String converterVersion, String configDigest) { }

    public Decision assessClaim(long userId, Source source, String authenticatedNodeHandle, boolean locking) {
        if (!properties.isEnabled()) return Decision.PAUSED;
        BimLwV2TemporaryPreviewProperties.Scope scope = properties.scope();
        if (!scope.nodeHandle().equals(authenticatedNodeHandle)) return Decision.FORBIDDEN;
        return assessPinned(userId, source, scope, locking, true);
    }

    public Decision assessInFlight(long userId, Source source, String authenticatedNodeHandle, boolean locking) {
        BimLwV2TemporaryPreviewProperties.Scope scope;
        try {
            scope = properties.pinnedScope();
        } catch (IllegalStateException missingPins) {
            return Decision.PAUSED;
        }
        if (!scope.nodeHandle().equals(authenticatedNodeHandle)) return Decision.FORBIDDEN;
        return assessPinned(userId, source, scope, locking, false);
    }

    private Decision assessPinned(long userId, Source source,
        BimLwV2TemporaryPreviewProperties.Scope scope, boolean locking, boolean newIntake) {
        Source pinned = new Source(scope.projectId(), scope.fileId(), scope.revisionId(), scope.revisionObjectId(),
            scope.objectVersionId(), scope.sourceChecksum(), scope.sourceSizeBytes());
        Decision authority = assessPinnedProjectSource(userId, source, pinned, scope.cohortKey(), locking, null);
        return authority == Decision.ALLOWED ? assessPinnedWindowsNode(scope.nodeHandle(), locking, newIntake) : authority;
    }

    Decision assessMacCandidateSource(long userId, BimLwV2TemporaryMacAuthority.SourcePin source, String cohortKey) {
        return assessMacCandidateSource(userId, source, cohortKey, true);
    }

    Decision assessMacCandidateSource(long userId, BimLwV2TemporaryMacAuthority.SourcePin source, String cohortKey,
        boolean locking) {
        return assessPinnedProjectSource(userId, source.source(), source.source(), cohortKey, locking, source, false);
    }

    Decision assessLegacyMacCandidateSource(long userId, BimLwV2TemporaryMacAuthority.SourcePin source,
        String cohortKey, boolean locking) {
        return assessPinnedProjectSource(userId, source.source(), source.source(), cohortKey, locking, source, true);
    }

    private Decision assessPinnedProjectSource(long userId, Source source, Source pinned, String cohortKey,
        boolean locking, BimLwV2TemporaryMacAuthority.SourcePin physical) {
        return assessPinnedProjectSource(userId, source, pinned, cohortKey, locking, physical, false);
    }

    private Decision assessPinnedProjectSource(long userId, Source source, Source pinned, String cohortKey,
        boolean locking, BimLwV2TemporaryMacAuthority.SourcePin physical, boolean legacy) {
        if (pinned.projectId() != source.projectId()) return Decision.PAUSED;
        if (!pinned.equals(source)) return Decision.SOURCE_CHANGED;
        if (locking && !TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Temporary preview authority requires the caller transaction");
        }
        var parameters = parameters(userId, source, cohortKey);
        boolean pooledMac = physical != null && auditedProjectPool;
        boolean ordinaryMac = pooledMac && !isTemporaryProject(source.projectId());
        if (legacy && !pooledMac) return Decision.PAUSED;
        var workspaceSql = ordinaryMac ? ORDINARY_MAC_WORKSPACE_SQL : WORKSPACE_SQL;
        if (locking) {
            Decision workspace = lockWorkspace(source.projectId(), parameters, workspaceSql);
            if (workspace != Decision.ALLOWED) return workspace;
            if (locks.lockActiveCompanyUsersForUpdate(List.of(userId)).size() != 1) return Decision.FORBIDDEN;
            locks.lockProjectAssignmentsForUpdate(List.of(userId), List.of(source.projectId()));
        }
        if (!locking && !one(workspaceSql, parameters, false)) return Decision.PAUSED;
        if (!one("""
            SELECT id FROM core_users
            WHERE id=:userId AND account_type='COMPANY' AND status='ACTIVE' AND deleted=0
            """, parameters, locking)
            || permissions.isProjectDenied(userId, source.projectId())
            || permissions.findDeniedPermissionCodes(userId, source.projectId()).stream()
                .anyMatch(REQUIRED_ACTIONS::contains)) {
            return Decision.FORBIDDEN;
        }
        if (!roles.isSuperAdmin(userId)
            && (!permissions.hasActiveProjectMembership(userId, source.projectId())
                || !one("""
                    SELECT id FROM collab_project_members
                    WHERE project_id=:projectId AND user_id=:userId
                      AND member_type='INTERNAL' AND status='ACTIVE'
                    """, parameters, locking))) {
            return Decision.FORBIDDEN;
        }
        if (pooledMac && (authorization == null ||
            !authorization.isAllowed(userId, source.projectId(), "COLLAB:ENTER:PROJECT", "PROJECT") ||
            !authorization.isAllowed(userId, source.projectId(), "BIM:VIEW_LIGHTWEIGHT:PROJECT", "PROJECT") ||
            !authorization.isAllowed(userId, source.projectId(), "FILE:VIEW:PROJECT", "PROJECT"))) {
            return Decision.FORBIDDEN;
        }
        // The Mac ledger has already resolved and, on writes, locked its route grant.
        if (physical == null && !one("""
            SELECT cohort.id
            FROM visualization_bim_lw_rollout_cohorts cohort
            JOIN visualization_bim_lw_rollout_cohort_projects project
              ON project.cohort_id=cohort.id AND project.cohort_version=cohort.cohort_version
            WHERE cohort.cohort_key=:cohortKey AND cohort.status='APPROVED'
              AND project.project_id=:projectId AND project.status='ALLOWED'
            """, parameters, locking)) return Decision.PAUSED;
        String sourceSql = legacy ? SOURCE_BASE_SQL + """
            AND file.file_kind IN ('MODEL','DOCUMENT') AND file.process_status='PROCESSED'
            AND ((file.mime_type='text/plain' AND revision.mime_type='text/plain'
                  AND version.content_type='text/plain' AND object.content_type='text/plain')
              OR (file.file_kind='DOCUMENT' AND file.mime_type='application/ifc' AND revision.mime_type='application/ifc'
                  AND version.content_type='application/ifc' AND object.content_type='application/ifc'))
            AND (SELECT COUNT(*) FROM data_file_object_versions ref WHERE ref.storage_object_id=object.id)=1
            """ : SOURCE_SQL;
        if (ordinaryMac && !legacy) {
            sourceSql += """
                AND LOWER(TRIM(file.mime_type))='application/ifc'
                AND LOWER(TRIM(revision.mime_type))='application/ifc'
                AND LOWER(TRIM(version.content_type))='application/ifc'
                AND LOWER(TRIM(object.content_type))='application/ifc'
                """;
        }
        if (physical != null) {
            sourceSql += " AND object.id=:storageObjectId AND BINARY object.exact_source_pin=BINARY :physicalVersion";
            parameters.addValue("storageObjectId", physical.storageObjectId()).addValue("physicalVersion", physical.physicalVersion());
        }
        return one(sourceSql, parameters, locking) ? Decision.ALLOWED : Decision.SOURCE_CHANGED;
    }

    private Decision assessPinnedWindowsNode(String nodeHandle, boolean locking, boolean newIntake) {
        String nodeSql = """
            SELECT node.id FROM visualization_bim_worker_nodes node
            JOIN visualization_bim_worker_node_certificates certificate ON certificate.node_id=node.id
            WHERE node.node_handle=:nodeHandle
              AND node.node_kind='WINDOWS_ONE_STOP' AND node.max_concurrency=1
              AND node.revoked_at IS NULL
              AND certificate.state='ACTIVE' AND certificate.valid_from <= UTC_TIMESTAMP(6)
              AND certificate.valid_until > UTC_TIMESTAMP(6)
            """ + (newIntake ? """
              AND node.status='ACTIVE' AND node.last_seen_at IS NOT NULL
              AND node.last_seen_at >= TIMESTAMPADD(SECOND,-30,UTC_TIMESTAMP(6))
            """ : " AND node.status IN ('ACTIVE','PAUSED')");
        if (!one(nodeSql, new MapSqlParameterSource("nodeHandle", nodeHandle), locking)) return Decision.WORKER_UNAVAILABLE;
        return Decision.ALLOWED;
    }

    private Decision lockWorkspace(long projectId, MapSqlParameterSource parameters) {
        return lockWorkspace(projectId, parameters, WORKSPACE_SQL);
    }

    private Decision lockWorkspace(long projectId, MapSqlParameterSource parameters, String expectedWorkspace) {
        if (locks.lockActiveProjectsForShare(List.of(projectId)).size()!=1) return Decision.FORBIDDEN;
        if (jdbc.queryForList("SELECT project_id FROM collab_project_spaces WHERE project_id=:projectId AND status='ACTIVE' FOR UPDATE",
            parameters, Long.class).size()!=1) return Decision.PAUSED;
        return one(expectedWorkspace, parameters, true) ? Decision.ALLOWED : Decision.PAUSED;
    }

    private boolean one(String sql, MapSqlParameterSource parameters, boolean locking) {
        return jdbc.queryForList(sql + (locking ? " FOR SHARE" : ""), parameters, Long.class).size() == 1;
    }

    private static MapSqlParameterSource parameters(
        long userId, Source source, String cohortKey
    ) {
        return new MapSqlParameterSource("userId", userId)
            .addValue("projectId", source.projectId()).addValue("fileId", source.fileId())
            .addValue("revisionId", source.revisionId()).addValue("revisionObjectId", source.revisionObjectId())
            .addValue("objectVersionId", source.objectVersionId()).addValue("checksum", source.checksum())
            .addValue("sizeBytes", source.sizeBytes()).addValue("cohortKey", cohortKey);
    }

    public enum Decision { ALLOWED, PAUSED, FORBIDDEN, SOURCE_CHANGED, WORKER_UNAVAILABLE }

    public record Source(long projectId, long fileId, long revisionId,
        long revisionObjectId, long objectVersionId, String checksum, long sizeBytes) { }

    private static final String WORKSPACE_SQL = """
        SELECT project.id FROM core_projects project
        JOIN data_project_storage_workspaces workspace ON workspace.project_id=project.id
        JOIN data_nas_directory_records directory
          ON directory.id=workspace.root_directory_id AND directory.project_id=project.id
        JOIN collab_project_spaces space ON space.project_id=project.id
        WHERE project.id=:projectId AND project.asset_source='TEMPORARY'
          AND project.deleted=0 AND project.status='ACTIVE' AND project.asset_status='ACTIVE'
          AND workspace.deleted=0 AND workspace.storage_mode='OBJECT_PRIMARY'
          AND workspace.workspace_status='READY' AND directory.deleted=0
          AND directory.root_node=1 AND directory.status='ACTIVE'
          AND directory.directory_mode='LOGICAL_OBJECT' AND space.status='ACTIVE'
        """;

    private static final String ORDINARY_MAC_WORKSPACE_SQL = """
        SELECT project.id FROM core_projects project
        JOIN data_project_storage_workspaces workspace ON workspace.project_id=project.id
        JOIN collab_project_spaces space ON space.project_id=project.id
        WHERE project.id=:projectId
          AND project.deleted=0 AND project.status='ACTIVE' AND project.asset_status='ACTIVE'
          AND workspace.deleted=0 AND space.status='ACTIVE'
          AND ((workspace.storage_mode='LEGACY_HYBRID' AND workspace.workspace_status='LEGACY_COMPATIBLE')
            OR (workspace.storage_mode='OBJECT_PRIMARY' AND workspace.workspace_status='READY'))
        """;

    private static final String SOURCE_BASE_SQL = """
        SELECT file.id FROM data_file_resources file
        JOIN data_file_revisions revision
          ON revision.project_id=file.project_id AND revision.file_id=file.id
          AND revision.id=file.current_revision_id
        JOIN data_file_revision_objects binding
          ON binding.project_id=revision.project_id AND binding.file_id=file.id
          AND binding.revision_id=revision.id
        JOIN data_file_object_versions version ON version.file_id=file.id
          AND version.id=binding.object_version_id
        JOIN data_storage_objects object ON object.id=version.storage_object_id
        WHERE file.project_id=:projectId AND file.id=:fileId
          AND LOWER(COALESCE(NULLIF(revision.original_name,''),file.original_name)) LIKE '%.ifc'
          AND file.deleted=0 AND file.delete_token=0
          AND file.logical_quarantine_record_id IS NULL AND file.source_state='SOURCE_ACTIVE'
          AND UPPER(COALESCE(file.process_status,'ACTIVE')) NOT IN
            ('ARCHIVED','QUARANTINED','DELETED','DELETE_REQUESTED','PENDING_DELETE')
          AND revision.id=:revisionId AND revision.status='READY'
          AND binding.id=:revisionObjectId AND binding.current_read=1 AND binding.retired_at IS NULL
          AND NOT EXISTS (SELECT 1 FROM data_file_revision_objects other
            WHERE other.project_id=file.project_id AND other.file_id=file.id AND other.revision_id=revision.id
              AND other.current_read=1 AND other.retired_at IS NULL AND other.id<>binding.id)
          AND version.id=:objectVersionId AND version.active=1 AND version.deleted=0
          AND version.delete_token=0 AND version.storage_state='OBJECT_STORED'
          AND version.migration_status IN ('COMPLETED','NOT_REQUIRED')
          AND object.deleted=0 AND object.delete_token=0 AND object.provider='MINIO'
          AND object.storage_state='OBJECT_STORED' AND object.migration_status IN ('COMPLETED','NOT_REQUIRED')
          AND object.exact_source_pin IS NOT NULL AND TRIM(object.exact_source_pin)<>''
          AND LOWER(TRIM(revision.checksum))=:checksum AND LOWER(TRIM(version.checksum))=:checksum
          AND LOWER(TRIM(object.checksum))=:checksum
          AND revision.size_bytes=:sizeBytes AND version.size_bytes=:sizeBytes AND object.size_bytes=:sizeBytes
        """;

    private static final String SOURCE_SQL = SOURCE_BASE_SQL + """
          AND file.file_kind='MODEL'
          AND LOWER(TRIM(SUBSTRING_INDEX(COALESCE(revision.mime_type,''),';',1)))
            IN ('application/ifc','application/x-step','model/ifc')
          AND LOWER(TRIM(SUBSTRING_INDEX(COALESCE(version.content_type,''),';',1)))
            IN ('application/ifc','application/x-step','model/ifc')
          AND LOWER(TRIM(SUBSTRING_INDEX(COALESCE(object.content_type,''),';',1)))
            IN ('application/ifc','application/x-step','model/ifc')
        """;
}
