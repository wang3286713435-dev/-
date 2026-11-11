package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Selects only target-compatible PENDING jobs and delegates the atomic state
 * transition to a strict-pending starter.
 */
@Repository
public class BimLwV2AttemptClaimRepository
    implements BimLwV2AttemptClaimPort {

    private final PendingJobFinder jobs;
    private final PendingAttemptStarter attempts;
    private final SecureRandom secureRandom;

    public BimLwV2AttemptClaimRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        BimLwV2PublicationRepository publicationRepository
    ) {
        this(jdbcTemplate, publicationRepository, null);
    }

    @Autowired
    public BimLwV2AttemptClaimRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        BimLwV2PublicationRepository publicationRepository,
        BimLwV2TemporaryPreviewPolicy temporaryPreview
    ) {
        this(
            request -> findMatchingPendingJobIds(jdbcTemplate, request, temporaryPreview),
            publicationRepository::startPendingAttempt,
            new SecureRandom()
        );
    }

    BimLwV2AttemptClaimRepository(
        PendingJobFinder jobs,
        PendingAttemptStarter attempts,
        SecureRandom secureRandom
    ) {
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.attempts = Objects.requireNonNull(attempts, "attempts");
        this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom");
    }

    @Override
    public List<ClaimedAttempt> claimPending(ClaimRequest request) {
        ClaimRequest safe = Objects.requireNonNull(request, "request");
        List<PendingJobCandidate> candidates = List.copyOf(
            jobs.findMatchingPendingJobs(safe)
        );
        if (candidates.size() > safe.maxJobs()) {
            throw new IllegalStateException(
                "BIM-LW pending job finder exceeded the claim batch"
            );
        }
        List<ClaimedAttempt> claimed = new ArrayList<>(candidates.size());
        for (PendingJobCandidate candidate : candidates) {
            long jobId = candidate.jobId();
            if (jobId <= 0L) {
                throw new IllegalStateException("BIM-LW pending job id is invalid");
            }
            String fencingToken = newFencingToken();
            String leaseOwner = newLeaseOwner(safe.leaseOwnerPrefix());
            var command = new BimLwV2PublicationRepository.StartAttemptCommand(
                jobId,
                safe.providerId(),
                safe.workerBuildId(),
                safe.converterVersion(),
                safe.providerVersion(),
                safe.configDigest(),
                fencingToken,
                leaseOwner,
                safe.leaseSeconds(),
                safe.authenticatedNodeHandle()
            );
            Optional<BimLwV2PublicationRepository.StartedAttempt> started =
                Objects.requireNonNull(
                    attempts.startPendingAttempt(command, candidate.fence()),
                    "started attempt"
                );
            started.ifPresent(attempt -> claimed.add(new ClaimedAttempt(
                new BimLwV2AttemptClaim(
                    attempt.attemptId(),
                    jobId,
                    attempt.leaseEpoch(),
                    fencingToken
                ),
                leaseOwner,
                safe.leaseSeconds(),
                attempt.joinedCallerTransaction()
            )));
        }
        return List.copyOf(claimed);
    }

    private String newFencingToken() {
        byte[] entropy = new byte[32];
        secureRandom.nextBytes(entropy);
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(entropy)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private String newLeaseOwner(String prefix) {
        byte[] entropy = new byte[16];
        secureRandom.nextBytes(entropy);
        return prefix + "-" + HexFormat.of().formatHex(entropy);
    }

    private static List<PendingJobCandidate> findMatchingPendingJobIds(
        NamedParameterJdbcTemplate jdbc,
        ClaimRequest request,
        BimLwV2TemporaryPreviewPolicy temporaryPreview
    ) {
        var scope = temporaryPreview == null ? null : temporaryPreview.intakeScope().orElse(null);
        boolean temporaryAllowed = scope != null && scope.nodeHandle().equals(request.authenticatedNodeHandle())
            && scope.workerBuildId().equals(request.workerBuildId())
            && scope.converterVersion().equals(request.converterVersion())
            && scope.configDigest().equals(request.configDigest());
        return jdbc.query("""
            SELECT job.id AS job_id,
                   cohort.id AS cohort_id,
                   cohort.cohort_version,
                   cohort.row_version AS cohort_row_version,
                   rollout_project.row_version AS project_row_version,
                   admission.id AS admission_id,
                   admission.row_version AS admission_row_version
            FROM visualization_bim_lw_jobs job
            JOIN visualization_bim_lw_rollout_admissions admission
              ON admission.job_id = job.id
             AND admission.project_id = job.project_id
             AND admission.model_id = job.model_id
             AND admission.file_id = job.file_id
             AND admission.revision_id = job.revision_id
             AND admission.source_revision_object_id =
                 job.source_revision_object_id
             AND admission.source_object_version_id =
                 job.source_object_version_id
             AND admission.desired_profile = job.desired_profile
             AND admission.package_schema_version =
                 job.package_schema_version
             AND admission.desired_worker_build_id =
                 job.desired_worker_build_id
             AND admission.desired_converter_version =
                 job.desired_converter_version
             AND admission.desired_config_hash = job.desired_config_hash
             AND admission.target_generation = job.target_generation
            JOIN visualization_bim_lw_rollout_cohorts cohort
              ON cohort.id = admission.cohort_id
             AND cohort.cohort_version = admission.cohort_version
            JOIN visualization_bim_lw_rollout_cohort_projects rollout_project
              ON rollout_project.cohort_id = cohort.id
             AND rollout_project.cohort_version = cohort.cohort_version
             AND rollout_project.project_id = job.project_id
            JOIN core_projects project
              ON project.id = job.project_id
            JOIN data_model_integrations model
              ON model.project_id = job.project_id
             AND model.id = job.model_id
             AND model.model_file_id = job.file_id
            JOIN data_file_resources file
              ON file.project_id = job.project_id
             AND file.id = job.file_id
            JOIN data_file_revisions revision
              ON revision.project_id = job.project_id
             AND revision.file_id = job.file_id
             AND revision.id = job.revision_id
            JOIN data_file_revision_objects source_binding
              ON source_binding.project_id = job.project_id
             AND source_binding.file_id = job.file_id
             AND source_binding.revision_id = job.revision_id
             AND source_binding.id = job.source_revision_object_id
             AND source_binding.object_version_id = job.source_object_version_id
            JOIN data_file_object_versions source_version
              ON source_version.file_id = job.file_id
             AND source_version.id = job.source_object_version_id
            JOIN data_storage_objects source_object
              ON source_object.id = source_version.storage_object_id
             AND source_object.id = job.source_storage_object_id
             AND source_object.exact_source_pin =
                 job.source_physical_object_version_id
            LEFT JOIN visualization_bim_lw_global_automation_policy global_policy
              ON global_policy.singleton_id = 1
            LEFT JOIN visualization_bim_lw_project_automation_policies project_policy
              ON project_policy.project_id = job.project_id
            WHERE job.status = 'PENDING'
              AND job.desired_profile = 'BIM_VIEW'
              AND job.package_schema_version = :packageSchemaVersion
              AND job.desired_worker_build_id = :workerBuildId
              AND job.desired_converter_version = :converterVersion
              AND job.desired_config_hash = :configDigest
              AND cohort.status = 'APPROVED'
              AND rollout_project.status = 'ALLOWED'
              AND admission.status = 'APPROVED'
              AND project.deleted = 0
              AND project.status = 'ACTIVE'
              AND project.asset_status = 'ACTIVE'
              AND model.deleted = 0
              AND model.delete_token = 0
              AND model.archived_at IS NULL
              AND model.published_revision_id = job.revision_id
              AND file.deleted = 0
              AND file.delete_token = 0
              AND file.logical_quarantine_record_id IS NULL
              AND UPPER(TRIM(COALESCE(file.process_status, ''))) NOT IN (
                  'ARCHIVED', 'QUARANTINED', 'DELETED',
                  'DELETE_REQUESTED', 'PENDING_DELETE'
              )
              AND file.source_state = 'SOURCE_ACTIVE'
              AND file.current_revision_id = job.revision_id
              AND revision.status = 'READY'
              AND source_binding.current_read = 1
              AND source_binding.retired_at IS NULL
              AND source_version.active = 1
              AND source_version.deleted = 0
              AND source_version.delete_token = 0
              AND source_version.storage_state = 'OBJECT_STORED'
              AND source_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
              AND source_object.deleted = 0
              AND source_object.delete_token = 0
              AND source_object.provider = 'MINIO'
              AND source_object.storage_state = 'OBJECT_STORED'
              AND source_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
              AND LOWER(TRIM(revision.checksum)) = job.source_checksum
              AND LOWER(TRIM(source_version.checksum)) = job.source_checksum
              AND LOWER(TRIM(source_object.checksum)) = job.source_checksum
              AND revision.size_bytes = job.source_size_bytes
              AND source_version.size_bytes = job.source_size_bytes
              AND source_object.size_bytes = job.source_size_bytes
              AND LOWER(TRIM(SUBSTRING_INDEX(
                  COALESCE(
                      job.source_mime_type,
                      revision.mime_type,
                      source_version.content_type,
                      source_object.content_type,
                      ''
                  ),
                  ';',
                  1
              ))) IN ('application/ifc', 'application/x-step', 'model/ifc')
              AND (
                (COALESCE(project.asset_source,'') <> 'TEMPORARY' AND (
                  (
                      job.priority_class = 'AUTO_NORMAL'
                      AND job.request_origin = 'AUTO'
                      AND global_policy.enabled = 1
                      AND project_policy.enabled = 1
                  )
                  OR (
                      job.priority_class = 'MANUAL_HIGH'
                      AND job.request_origin = 'MANUAL'
                      AND job.requested_by_user_id IS NOT NULL
                      AND EXISTS (
                          SELECT 1
                          FROM core_users actor
                          JOIN collab_project_members member
                            ON member.user_id = actor.id
                           AND member.project_id = job.project_id
                           AND member.member_type = 'INTERNAL'
                           AND member.status = 'ACTIVE'
                          JOIN core_user_project_roles user_role
                            ON user_role.user_id = actor.id
                           AND user_role.project_id = job.project_id
                           AND user_role.deleted = 0
                          JOIN core_roles role
                            ON role.id = user_role.role_id
                           AND role.deleted = 0
                           AND role.template_status = 'ACTIVE'
                          JOIN core_role_permissions assignment
                            ON assignment.role_id = role.id
                           AND assignment.deleted = 0
                          JOIN core_permissions permission
                            ON permission.id = assignment.permission_id
                           AND permission.deleted = 0
                           AND permission.code = 'VISUALIZATION_LIGHTWEIGHT_REQUEST'
                          WHERE actor.id = job.requested_by_user_id
                            AND actor.status = 'ACTIVE'
                            AND actor.deleted = 0
                      )
                  )
                ))
                OR (
                    :temporaryAllowed = TRUE AND project.asset_source = 'TEMPORARY'
                    AND job.project_id = :temporaryProjectId AND job.file_id = :temporaryFileId
                    AND job.revision_id = :temporaryRevisionId
                    AND job.source_revision_object_id = :temporaryRevisionObjectId
                    AND job.source_object_version_id = :temporaryObjectVersionId
                    AND job.source_checksum = :temporaryChecksum AND job.source_size_bytes = :temporarySizeBytes
                    AND cohort.cohort_key = :temporaryCohortKey
                    AND job.priority_class = 'MANUAL_HIGH' AND job.request_origin = 'MANUAL'
                    AND job.requested_by_user_id IS NOT NULL
                )
              )
            ORDER BY job.priority_rank, job.first_queued_at, job.id
            LIMIT :maxJobs
            """, new MapSqlParameterSource()
            .addValue(
                "packageSchemaVersion",
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION
            )
            .addValue("workerBuildId", request.workerBuildId())
            .addValue("converterVersion", request.converterVersion())
            .addValue("configDigest", request.configDigest())
            .addValue("temporaryAllowed", temporaryAllowed)
            .addValue("temporaryProjectId", scope == null ? 0L : scope.projectId())
            .addValue("temporaryFileId", scope == null ? 0L : scope.fileId())
            .addValue("temporaryRevisionId", scope == null ? 0L : scope.revisionId())
            .addValue("temporaryRevisionObjectId", scope == null ? 0L : scope.revisionObjectId())
            .addValue("temporaryObjectVersionId", scope == null ? 0L : scope.objectVersionId())
            .addValue("temporaryChecksum", scope == null ? "" : scope.sourceChecksum())
            .addValue("temporarySizeBytes", scope == null ? 0L : scope.sourceSizeBytes())
            .addValue("temporaryCohortKey", scope == null ? "" : scope.cohortKey())
            .addValue("maxJobs", request.maxJobs()), (row, rowNumber) ->
                new PendingJobCandidate(
                    row.getLong("job_id"),
                    new AdmissionFence(
                        row.getLong("cohort_id"),
                        row.getLong("cohort_version"),
                        row.getLong("cohort_row_version"),
                        row.getLong("project_row_version"),
                        row.getLong("admission_id"),
                        row.getLong("admission_row_version")
                    )
                ));
    }

    @FunctionalInterface
    interface PendingJobFinder {
        List<PendingJobCandidate> findMatchingPendingJobs(ClaimRequest request);
    }

    @FunctionalInterface
    interface PendingAttemptStarter {
        Optional<BimLwV2PublicationRepository.StartedAttempt> startPendingAttempt(
            BimLwV2PublicationRepository.StartAttemptCommand command,
            AdmissionFence expectedFence
        );
    }

    record PendingJobCandidate(long jobId, AdmissionFence fence) {
        PendingJobCandidate {
            if (jobId <= 0L) {
                throw new IllegalArgumentException(
                    "BIM-LW pending job id is invalid"
                );
            }
            Objects.requireNonNull(fence, "fence");
        }
    }
}
