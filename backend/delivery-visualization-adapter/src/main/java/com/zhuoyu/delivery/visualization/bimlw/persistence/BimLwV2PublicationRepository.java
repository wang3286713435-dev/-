package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionDecision;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionFence;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.AdmissionSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2RetryAdmissionPort.RetryTarget;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class BimLwV2PublicationRepository {

    private static final int ADMITTED_JOB_LOCK_ATTEMPTS = 5;

    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.USE_LONG_FOR_INTS);

    private static final Set<String> REQUIRED_ARTIFACT_SLOTS = Set.of(
        "FRAGMENTS_MODEL",
        "PROPERTIES",
        "RELATIONS",
        "COMPONENT_INDEX",
        "MODEL_METADATA",
        "QUALITY_REPORT",
        "THUMBNAIL_IMAGE",
        "PREVIEW_IMAGE"
    );

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final BimLwV2TemporaryMetadataTransactions temporaryTransactions;
    private final BimLwV2RetryAdmissionPort rolloutAdmission;
    private final TransactionTemplate callerAdmissionTransaction;
    private boolean submissionEnabled = true;
    private BimLwV2TemporaryPreviewPolicy temporaryPreview;
    private BimLwMacManualRoute macManualRoute;

    @Autowired(required = false)
    void setMacManualRoute(BimLwMacManualRoute macManualRoute) {
        this.macManualRoute = Objects.requireNonNull(macManualRoute, "macManualRoute");
    }

    @Autowired
    public void setTemporaryPreview(BimLwV2TemporaryPreviewPolicy temporaryPreview) {
        this.temporaryPreview = Objects.requireNonNull(temporaryPreview, "temporaryPreview");
    }

    @Value("${delivery.bim-lw.submission.enabled:false}")
    void setSubmissionEnabled(boolean submissionEnabled) {
        this.submissionEnabled = submissionEnabled;
    }

    @Autowired
    public BimLwV2PublicationRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        BimLwV2RetryAdmissionPort rolloutAdmission
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.temporaryTransactions = new BimLwV2TemporaryMetadataTransactions(jdbcTemplate, transactionManager);
        this.rolloutAdmission = Objects.requireNonNull(
            rolloutAdmission,
            "rolloutAdmission"
        );
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.callerAdmissionTransaction = mandatoryTransaction(transactionManager);
        this.transactionTemplate.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.transactionTemplate.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    public BimLwV2PublicationRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.temporaryTransactions = new BimLwV2TemporaryMetadataTransactions(jdbcTemplate, transactionManager);
        this.rolloutAdmission = null;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.callerAdmissionTransaction = mandatoryTransaction(transactionManager);
        this.transactionTemplate.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.transactionTemplate.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    public static Set<String> requiredArtifactSlots() {
        return REQUIRED_ARTIFACT_SLOTS;
    }

    private static TransactionTemplate mandatoryTransaction(PlatformTransactionManager manager) {
        var template = new TransactionTemplate(manager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        return template;
    }

    public long createOrFindJob(CreateJobCommand command) {
        return createOrFindJob(command, () -> { });
    }

    /** Runs exact-source preparation inside the same retryable job transaction. */
    public long createOrFindJob(
        CreateJobCommand command,
        Runnable sourcePreparation
    ) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(sourcePreparation, "sourcePreparation");
        if (!BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
            command.packageSchemaVersion()
        )) {
            throw new IllegalArgumentException(
                "new BIM-LW jobs require the exact-source V3 manifest"
            );
        }
        validateDesiredTarget(
            command.desiredWorkerBuildId(),
            command.desiredConverterVersion(),
            command.desiredConfigHash()
        );
        Long result = transactionTemplate.execute(status -> {
            if (isTemporaryProject(command.projectId())
                || macAssigned(command.projectId())) {
                throw new IllegalStateException("This preview requires exact rollout admission");
            }
            sourcePreparation.run();
            return createOrFindJobInTransaction(command, null);
        });
        if (result == null) {
            throw new IllegalStateException("BIM-LW job transaction did not return an ID");
        }
        return result;
    }

    /**
     * Creates/reuses one exact job and its approved rollout admission in the
     * same transaction. An absent or ambiguous approved project rollout leaves
     * no newly-created job behind.
     */
    public OptionalLong createOrFindAdmittedJob(
        CreateJobCommand command,
        String actorPrincipal,
        String reason
    ) {
        return createOrFindAdmittedJob(
            command,
            () -> { },
            actorPrincipal,
            reason
        );
    }

    /** Runs exact-source preparation atomically with job and admission creation. */
    public OptionalLong createOrFindAdmittedJob(
        CreateJobCommand command,
        Runnable sourcePreparation,
        String actorPrincipal,
        String reason
    ) {
        return createOrFindAdmittedJob(command, sourcePreparation, actorPrincipal, reason, false, false);
    }

    public OptionalLong createOrFindQualifiedLegacyMacJob(CreateJobCommand command, String actorPrincipal, String reason) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("Legacy Mac admission requires its caller write transaction");
        }
        return createOrFindAdmittedJob(command, () -> {}, actorPrincipal, reason, true, true);
    }

    public OptionalLong createOrFindMacJob(CreateJobCommand command, Runnable prepare, String actor, String reason) {
        return createOrFindAdmittedJob(command, prepare, actor, reason, true, false);
    }

    public <T> T inMacAdmissionTransaction(Supplier<T> work) {
        return executeWithLockRetry(() -> transactionTemplate.execute(status -> work.get()),
            ADMITTED_JOB_LOCK_ATTEMPTS, BimLwV2PublicationRepository::backoffAfterLockContention);
    }

    private OptionalLong createOrFindAdmittedJob(CreateJobCommand command, Runnable sourcePreparation,
        String actorPrincipal, String reason, boolean callerOwnsTransaction, boolean qualifiedLegacy) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(sourcePreparation, "sourcePreparation");
        String actor = requireAuditText("actorPrincipal", actorPrincipal, 128);
        String safeReason = requireAuditText("reason", reason, 512);
        if (!BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
            command.packageSchemaVersion()
        )) {
            throw new IllegalArgumentException(
                "new BIM-LW jobs require the exact-source V3 manifest"
            );
        }
        validateDesiredTarget(
            command.desiredWorkerBuildId(),
            command.desiredConverterVersion(),
            command.desiredConfigHash()
        );
        var template = callerOwnsTransaction ? callerAdmissionTransaction : transactionTemplate;
        Supplier<OptionalLong> attempt = () -> template.execute(status -> {
                boolean temporary = isTemporaryProject(command.projectId());
                boolean mac = macAssigned(command.projectId());
                BimLwMacManualRoute.Target macTarget = mac ? assessMacSubmission(command) : null;
                if (mac && macTarget == null
                    || !mac && (callerOwnsTransaction || temporary && !temporaryCommandAllowed(command, true))) {
                    return OptionalLong.empty();
                }
                if (qualifiedLegacy && !hasQualifiedLegacyEvidence(command)) return OptionalLong.empty();
                sourcePreparation.run();
                if (mac && !macManualRoute.recordProjectForAdmission(command.projectId(), macTarget, actor)) {
                    status.setRollbackOnly();
                    return OptionalLong.empty();
                }
                long jobId = createOrFindJobInTransaction(command, macTarget);
                AdmittedJobTarget target = lockAdmittedJobTarget(jobId);
                List<ApprovedRollout> rollouts = lockApprovedRollouts(
                    target.projectId(),
                    mac ? macTarget.cohortKey() : temporary ? temporaryPreview.intakeScope().orElseThrow().cohortKey() : null,
                    mac ? macTarget.cohortVersion() : null
                );
                if (rollouts.size() != 1) {
                    status.setRollbackOnly();
                    return OptionalLong.empty();
                }
                ApprovedRollout rollout = rollouts.get(0);
                if (mac && rollout.cohortId() != macTarget.cohortId()) {
                    status.setRollbackOnly();
                    return OptionalLong.empty();
                }
                ExistingAdmission existing = lockExistingAdmission(jobId);
                if (existing != null) {
                    if (!existing.matches(rollout, target)
                        || !"APPROVED".equals(existing.status())) {
                        status.setRollbackOnly();
                        return OptionalLong.empty();
                    }
                    return OptionalLong.of(jobId);
                }
                insertAdmission(rollout, target, actor, safeReason);
                return OptionalLong.of(jobId);
            });
        // Retrying inside an already-failed caller transaction cannot recover a deadlock.
        OptionalLong result = callerOwnsTransaction ? attempt.get()
            : executeWithLockRetry(attempt, ADMITTED_JOB_LOCK_ATTEMPTS, BimLwV2PublicationRepository::backoffAfterLockContention);
        return result == null ? OptionalLong.empty() : result;
    }

    private boolean hasQualifiedLegacyEvidence(CreateJobCommand command) {
        return jdbcTemplate.queryForList("""
            SELECT evidence.revision_object_id
            FROM visualization_bim_lw_mac_legacy_ifc_evidence evidence
            JOIN data_file_object_versions version ON version.id=evidence.object_version_id
                AND version.file_id=evidence.file_id AND version.storage_object_id=evidence.storage_object_id
            JOIN data_storage_objects object ON object.id=evidence.storage_object_id
                AND evidence.physical_pin_digest=SHA2(object.exact_source_pin,256)
            WHERE evidence.project_id=:project AND evidence.file_id=:file AND evidence.revision_id=:revision
                AND evidence.revision_object_id=:binding AND evidence.object_version_id=:version
                AND evidence.source_checksum=:checksum AND evidence.source_size=:size
            """, new MapSqlParameterSource("project",command.projectId()).addValue("file",command.fileId())
                .addValue("revision",command.revisionId()).addValue("binding",command.sourceRevisionObjectId())
                .addValue("version",command.sourceObjectVersionId()).addValue("checksum",command.sourceChecksum())
                .addValue("size",command.sourceSizeBytes()), Long.class).size() == 1;
    }

    static <T> T executeWithLockRetry(
        Supplier<T> action,
        int maxAttempts,
        IntConsumer backoff
    ) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(backoff, "backoff");
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return action.get();
            } catch (CannotAcquireLockException exception) {
                if (attempt >= maxAttempts) {
                    throw exception;
                }
                backoff.accept(attempt);
            }
        }
    }

    private static void backoffAfterLockContention(int attempt) {
        long ceilingMillis = Math.min(50L, 5L << Math.min(attempt - 1, 3));
        long delayMillis = ThreadLocalRandom.current().nextLong(
            1L,
            ceilingMillis + 1L
        );
        LockSupport.parkNanos(delayMillis * 1_000_000L);
    }

    private AdmittedJobTarget lockAdmittedJobTarget(long jobId) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT id, target_generation, project_id, model_id, file_id,
                       revision_id, source_revision_object_id,
                       source_object_version_id, desired_profile,
                       package_schema_version, desired_worker_build_id,
                       desired_converter_version, desired_config_hash
                FROM visualization_bim_lw_jobs
                WHERE id = :jobId AND status = 'PENDING'
                FOR UPDATE
                """, Map.of("jobId", jobId), (row, rowNumber) ->
                new AdmittedJobTarget(
                    row.getLong("id"), row.getLong("target_generation"),
                    row.getLong("project_id"), row.getLong("model_id"),
                    row.getLong("file_id"), row.getLong("revision_id"),
                    row.getLong("source_revision_object_id"),
                    row.getLong("source_object_version_id"),
                    row.getString("desired_profile"),
                    row.getString("package_schema_version"),
                    row.getString("desired_worker_build_id"),
                    row.getString("desired_converter_version"),
                    row.getString("desired_config_hash")
                )
            );
        } catch (EmptyResultDataAccessException missing) {
            throw new IllegalStateException(
                "BIM-LW admitted job is no longer pending", missing
            );
        }
    }

    private boolean isTemporaryProject(long projectId) {
        if (temporaryPreview != null) return temporaryPreview.isTemporaryProject(projectId);
        if (!jdbcTemplate.queryForList("SELECT id FROM core_projects WHERE id=:projectId AND asset_source='TEMPORARY'",
            Map.of("projectId", projectId), Long.class).isEmpty()) throw new IllegalStateException("Temporary preview policy is required");
        return false;
    }

    private boolean temporaryCommandAllowed(CreateJobCommand command, boolean locking) {
        return command.requestedByUserId() != null
            && "MANUAL_HIGH".equals(command.priorityClass()) && "MANUAL".equals(command.requestOrigin())
            && temporaryPreview.assess(command.requestedByUserId(), new BimLwV2TemporaryPreviewPolicy.Source(
                command.projectId(), command.fileId(), command.revisionId(), command.sourceRevisionObjectId(),
                command.sourceObjectVersionId(), command.sourceChecksum(), command.sourceSizeBytes()), locking)
                == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED
            && temporaryPreview.matchesRuntime(command.projectId(), command.desiredWorkerBuildId(),
                command.desiredConverterVersion(), command.desiredConfigHash());
    }

    private boolean macAssigned(long projectId) {
        return macManualRoute != null && macManualRoute.assignedTo(projectId);
    }

    private BimLwMacManualRoute.Target assessMacSubmission(CreateJobCommand command) {
        if (command.requestedByUserId() == null || !"MANUAL_HIGH".equals(command.priorityClass())
            || !"MANUAL".equals(command.requestOrigin()) || !"BIM_VIEW".equals(command.desiredProfile())
            || !"application/ifc".equals(normalizeMimeType(command.sourceMimeType()))) return null;
        var assessment = macManualRoute.assess(command.requestedByUserId(),
            new BimLwV2TemporaryPreviewPolicy.Source(command.projectId(), command.fileId(), command.revisionId(),
                command.sourceRevisionObjectId(), command.sourceObjectVersionId(), command.sourceChecksum(),
                command.sourceSizeBytes()), true);
        var target = assessment.target();
        return assessment.decision() == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED
            && target.cohortId() > 0 && target.cohortVersion() > 0
            && target.cohortKey() != null && !target.cohortKey().isBlank()
            && command.desiredWorkerBuildId().equals(target.workerBuildId())
            && command.desiredConverterVersion().equals(target.converterVersion())
            && command.desiredConfigHash().equals(target.configDigest()) ? target : null;
    }

    private List<ApprovedRollout> lockApprovedRollouts(long projectId, String cohortKey, Long cohortVersion) {
        return jdbcTemplate.query("""
            SELECT cohort.id, cohort.cohort_version,
                   cohort.row_version AS cohort_row_version,
                   rollout_project.row_version AS project_row_version
            FROM visualization_bim_lw_rollout_cohorts cohort
            JOIN visualization_bim_lw_rollout_cohort_projects rollout_project
              ON rollout_project.cohort_id = cohort.id
             AND rollout_project.cohort_version = cohort.cohort_version
             AND rollout_project.project_id = :projectId
            WHERE cohort.status = 'APPROVED'
              AND rollout_project.status = 'ALLOWED'
              AND (:cohortKey IS NULL OR cohort.cohort_key = :cohortKey)
              AND (:cohortVersion IS NULL OR cohort.cohort_version = :cohortVersion)
            ORDER BY cohort.cohort_version DESC, cohort.id DESC
            LIMIT 2
            """ + (cohortVersion == null ? " FOR UPDATE" : " FOR SHARE OF cohort, rollout_project"),
            new MapSqlParameterSource("projectId", projectId).addValue("cohortKey", cohortKey)
                .addValue("cohortVersion", cohortVersion), (row, rowNumber) ->
            new ApprovedRollout(
                row.getLong("id"), row.getLong("cohort_version"),
                row.getLong("cohort_row_version"),
                row.getLong("project_row_version")
            )
        );
    }

    private ExistingAdmission lockExistingAdmission(long jobId) {
        List<ExistingAdmission> rows = jdbcTemplate.query("""
            SELECT id, cohort_id, cohort_version, job_id,
                   project_id, model_id, file_id, revision_id,
                   source_revision_object_id, source_object_version_id,
                   desired_profile, package_schema_version,
                   desired_worker_build_id, desired_converter_version,
                   desired_config_hash, target_generation, status
            FROM visualization_bim_lw_rollout_admissions
            WHERE job_id = :jobId
            LIMIT 2
            FOR UPDATE
            """, Map.of("jobId", jobId), (row, rowNumber) ->
            new ExistingAdmission(
                row.getLong("id"), row.getLong("cohort_id"),
                row.getLong("cohort_version"), row.getLong("job_id"),
                row.getLong("project_id"), row.getLong("model_id"),
                row.getLong("file_id"), row.getLong("revision_id"),
                row.getLong("source_revision_object_id"),
                row.getLong("source_object_version_id"),
                row.getString("desired_profile"),
                row.getString("package_schema_version"),
                row.getString("desired_worker_build_id"),
                row.getString("desired_converter_version"),
                row.getString("desired_config_hash"),
                row.getLong("target_generation"), row.getString("status")
            )
        );
        if (rows.size() > 1) {
            throw new IllegalStateException(
                "BIM-LW job has multiple rollout admissions"
            );
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void insertAdmission(
        ApprovedRollout rollout,
        AdmittedJobTarget target,
        String actor,
        String reason
    ) {
        String admissionKey = sha256(String.join("|",
            "bim-lw-rollout-admission-v1",
            Long.toString(rollout.cohortId()),
            Long.toString(rollout.cohortVersion()),
            Long.toString(target.jobId()),
            Long.toString(target.targetGeneration())
        ));
        var parameters = new MapSqlParameterSource()
            .addValue("admissionKey", admissionKey)
            .addValue("cohortId", rollout.cohortId())
            .addValue("cohortVersion", rollout.cohortVersion())
            .addValue("jobId", target.jobId())
            .addValue("projectId", target.projectId())
            .addValue("modelId", target.modelId())
            .addValue("fileId", target.fileId())
            .addValue("revisionId", target.revisionId())
            .addValue("sourceRevisionObjectId", target.sourceRevisionObjectId())
            .addValue("sourceObjectVersionId", target.sourceObjectVersionId())
            .addValue("desiredProfile", target.desiredProfile())
            .addValue("packageSchemaVersion", target.packageSchemaVersion())
            .addValue("workerBuildId", target.desiredWorkerBuildId())
            .addValue("converterVersion", target.desiredConverterVersion())
            .addValue("configHash", target.desiredConfigHash())
            .addValue("targetGeneration", target.targetGeneration())
            .addValue("actor", actor)
            .addValue("reason", reason);
        var keys = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_bim_lw_rollout_admissions (
                admission_key, cohort_id, cohort_version, job_id,
                project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version,
                desired_config_hash, target_generation,
                status, approved_by, approval_reason
            ) VALUES (
                :admissionKey, :cohortId, :cohortVersion, :jobId,
                :projectId, :modelId, :fileId, :revisionId,
                :sourceRevisionObjectId, :sourceObjectVersionId,
                :desiredProfile, :packageSchemaVersion,
                :workerBuildId, :converterVersion,
                :configHash, :targetGeneration,
                'APPROVED', :actor, :reason
            )
            """, parameters, keys, new String[] {"id"});
        Number admissionId = keys.getKey();
        if (admissionId == null) {
            throw new IllegalStateException("BIM-LW admission ID was not returned");
        }
        jdbcTemplate.update("""
            INSERT INTO visualization_bim_lw_rollout_decisions (
                event_id, idempotency_key, cohort_id, admission_id,
                project_id, scope_type, decision_type,
                previous_status, resulting_status,
                expected_row_version, resulting_row_version,
                actor_principal, reason
            ) VALUES (
                :eventId, :decisionKey, :cohortId, :admissionId,
                :projectId, 'ADMISSION', 'ADMISSION_APPROVED',
                NULL, 'APPROVED', NULL, 0, :actor, :reason
            )
            """, parameters
                .addValue("eventId", UUID.randomUUID().toString())
                .addValue("decisionKey", sha256(
                    "bim-lw-rollout-decision-v1|" + admissionKey
                ))
                .addValue("admissionId", admissionId.longValue()));
    }

    private static String requireAuditText(
        String name,
        String value,
        int maxLength
    ) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(name + " is invalid");
        }
        return value.trim();
    }

    private long createOrFindJobInTransaction(CreateJobCommand command, BimLwMacManualRoute.Target macTarget) {
        var parameters = new MapSqlParameterSource()
            .addValue("jobKey", command.jobKey())
            .addValue("projectId", command.projectId())
            .addValue("modelId", command.modelId())
            .addValue("fileId", command.fileId())
            .addValue("revisionId", command.revisionId())
            .addValue("sourceRevisionObjectId", command.sourceRevisionObjectId())
            .addValue("sourceObjectVersionId", command.sourceObjectVersionId())
            .addValue("desiredProfile", command.desiredProfile())
            .addValue("packageSchemaVersion", command.packageSchemaVersion())
            .addValue("desiredWorkerBuildId", command.desiredWorkerBuildId())
            .addValue("desiredConverterVersion", command.desiredConverterVersion())
            .addValue("desiredConfigHash", command.desiredConfigHash())
            .addValue("sourceChecksum", command.sourceChecksum())
            .addValue("sourceSizeBytes", command.sourceSizeBytes())
            .addValue("sourceMimeType", command.sourceMimeType())
            .addValue("priorityClass", command.priorityClass())
            .addValue("requestOrigin", command.requestOrigin())
            .addValue("requestedByUserId", command.requestedByUserId());
        TargetScope targetScope = targetScope(command);
        CanonicalPublicationTarget canonical =
            lockCanonicalTargetScopeForPublication(targetScope);
        CanonicalPhysicalSource physicalSource = canonicalPhysicalSource(
            canonical
        );
        verifyCanonicalPublicationTarget(
            canonical,
            publicationJobState(command, physicalSource)
        );
        if (macTarget != null ? !macTarget.equals(assessMacSubmission(command))
            : macAssigned(command.projectId()) ||
                (isTemporaryProject(command.projectId()) && !temporaryCommandAllowed(command, true))) {
            throw new com.zhuoyu.delivery.shared.exception.BusinessException(
                "BIM_LW_QUEUE_PAUSED", "临时项目的模型预览准入已暂停或发生变化",
                org.springframework.http.HttpStatus.CONFLICT);
        }
        parameters
            .addValue("sourceStorageObjectId", physicalSource.storageObjectId())
            .addValue(
                "sourcePhysicalObjectVersionId",
                physicalSource.physicalObjectVersionId()
            );

        Long existingJobKeyId = findExistingJobKey(parameters);
        if (existingJobKeyId != null) {
            verifyJobIdentity(existingJobKeyId, command, physicalSource);
            return existingJobKeyId;
        }
        Long existingTargetId = findExistingTargetJob(parameters);
        if (existingTargetId != null) {
            verifyJobIdentity(existingTargetId, command, physicalSource);
            return existingTargetId;
        }
        Long nextGeneration = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(target_generation), 0) + 1
            FROM visualization_bim_lw_jobs
            WHERE project_id = :projectId
              AND model_id = :modelId
              AND revision_id = :revisionId
              AND source_object_version_id = :sourceObjectVersionId
              AND desired_profile = :desiredProfile
            """, parameters, Long.class);
        if (nextGeneration == null || nextGeneration <= 0) {
            throw new IllegalStateException("BIM-LW target generation was not resolved");
        }
        parameters.addValue("targetGeneration", nextGeneration);
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_bim_lw_jobs (
                job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                source_storage_object_id, source_physical_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version, desired_config_hash,
                target_generation,
                source_checksum, source_size_bytes, source_mime_type,
                priority_class, request_origin, requested_by_user_id,
                first_queued_at
            ) VALUES (
                :jobKey, :projectId, :modelId, :fileId, :revisionId,
                :sourceRevisionObjectId, :sourceObjectVersionId,
                :sourceStorageObjectId, :sourcePhysicalObjectVersionId,
                :desiredProfile, :packageSchemaVersion,
                :desiredWorkerBuildId, :desiredConverterVersion, :desiredConfigHash,
                :targetGeneration,
                :sourceChecksum, :sourceSizeBytes, :sourceMimeType,
                :priorityClass, :requestOrigin, :requestedByUserId,
                NOW()
            )
            """, parameters, keyHolder, new String[] {"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("BIM-LW job ID was not returned");
        }
        long jobId = key.longValue();
        verifyJobIdentity(jobId, command, physicalSource);
        supersedeOlderTargets(command, jobId);
        return jobId;
    }

    public StartedAttempt startAttempt(StartAttemptCommand command) {
        return startAttempt(command, StartPolicy.STARTABLE, null, false)
            .orElseThrow(() -> new IllegalStateException(
                "BIM-LW job lost its startable status"
            ));
    }

    public Optional<StartedAttempt> startPendingAttempt(
        StartAttemptCommand command
    ) {
        return startAttempt(command, StartPolicy.PENDING_ONLY, null, false);
    }

    public Optional<StartedAttempt> startPendingAttempt(
        StartAttemptCommand command,
        AdmissionFence expectedFence
    ) {
        Objects.requireNonNull(expectedFence, "expectedFence");
        return startAttempt(
            command,
            StartPolicy.PENDING_ONLY,
            expectedFence,
            true
        );
    }

    /** Exact local claim. The caller must already hold its execution slot and isolate the data plane. */
    public Optional<StartedAttempt> startExactPendingAttempt(
        StartAttemptCommand command,
        AdmissionFence expectedFence,
        ExactPendingIdentity identity,
        BimLwV2AttemptOwnershipProbe slot
    ) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(expectedFence, "expectedFence");
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(slot, "slot");
        if (command.jobId() != identity.jobId() || command.authenticatedNodeHandle() != null) {
            return Optional.empty();
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("BIM-LW exact claim requires its own committed transaction");
        }
        slot.assertOwned();
        return startAttempt(command, StartPolicy.PENDING_ONLY, expectedFence, true,
            new ExactPendingClaim(identity, slot));
    }

    private Optional<StartedAttempt> startAttempt(
        StartAttemptCommand command,
        StartPolicy policy,
        AdmissionFence expectedFence,
        boolean requireRolloutAdmission
    ) {
        return startAttempt(command, policy, expectedFence, requireRolloutAdmission, null);
    }

    private Optional<StartedAttempt> startAttempt(
        StartAttemptCommand command,
        StartPolicy policy,
        AdmissionFence expectedFence,
        boolean requireRolloutAdmission,
        ExactPendingClaim exact
    ) {
        TargetScope identified = readJobTargetScope(command.jobId());
        if (exact != null && !exact.identity().matches(identified)) return Optional.empty();
        boolean temporary = isTemporaryProject(identified.projectId());
        org.springframework.transaction.support.TransactionCallback<Optional<StartedAttempt>> work = status -> {
            if (exact != null) {
                if (!status.isNewTransaction()) {
                    throw new IllegalStateException("BIM-LW exact claim cannot join an outer transaction");
                }
                exact.slot().assertOwned();
            }
            TargetScope unlockedScope = readJobTargetScope(command.jobId());
            if (!identified.equals(unlockedScope)) throw new IllegalStateException("BIM-LW target changed before claim transaction");
            boolean mac = macAssigned(unlockedScope.projectId());
            if (mac != (exact != null)) return Optional.empty();
            if (temporary && !mac
                && (!requireRolloutAdmission || !claimPolicyAllows(command.jobId(), unlockedScope.projectId(), command.authenticatedNodeHandle()))) {
                return Optional.empty();
            }
            CanonicalPublicationTarget canonical =
                lockCanonicalTargetScopeForPublication(unlockedScope);
            DesiredTargetState desiredTarget = lockJob(command.jobId());
            if (exact != null && !exact.identity().matches(desiredTarget)) return Optional.empty();
            if (!unlockedScope.equals(desiredTarget.targetScope())) {
                throw new IllegalStateException(
                    "BIM-LW job target scope changed while acquiring its canonical lock"
                );
            }
            verifyCanonicalPublicationTarget(
                canonical,
                publicationJobState(desiredTarget)
            );
            if (!policy.accepts(desiredTarget.status())) {
                if (policy == StartPolicy.STARTABLE) {
                    throw new IllegalStateException(
                        "BIM-LW job is not startable"
                    );
                }
                return Optional.empty();
            }
            verifyDesiredAttemptTarget(desiredTarget, command);
            if (isTemporaryProject(unlockedScope.projectId()) && !requireRolloutAdmission) {
                return Optional.empty();
            }
            if (requireRolloutAdmission) {
                if (rolloutAdmission == null) {
                    throw new IllegalStateException(
                        "BIM-LW rollout admission is unavailable"
                    );
                }
                AdmissionSnapshot assessment = Objects.requireNonNull(
                    rolloutAdmission.lockAndEvaluate(
                        retryTarget(desiredTarget),
                        expectedFence
                    ),
                    "BIM-LW rollout admission assessment"
                );
                if (assessment.decision() != AdmissionDecision.ADMITTED) {
                    return Optional.empty();
                }
                if (mac ? macManualRoute.forClaim(exact.identity(), exact.slot())
                        != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED
                    : !claimPolicyAllows(command.jobId(), unlockedScope.projectId(), command.authenticatedNodeHandle())) {
                    return Optional.empty();
                }
            }
            Integer activeCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM visualization_bim_lw_attempts
                WHERE job_id = :jobId AND active_job_id IS NOT NULL
                """, Map.of("jobId", command.jobId()), Integer.class);
            if (activeCount == null || activeCount != 0) {
                throw new IllegalStateException("BIM-LW job already has an active attempt");
            }
            Integer attemptNo = jdbcTemplate.queryForObject("""
                SELECT COALESCE(MAX(attempt_no), 0) + 1
                FROM visualization_bim_lw_attempts
                WHERE job_id = :jobId
                """, Map.of("jobId", command.jobId()), Integer.class);
            if (attemptNo == null) {
                throw new IllegalStateException("BIM-LW attempt number was not resolved");
            }
            var parameters = new MapSqlParameterSource()
                .addValue("jobId", command.jobId())
                .addValue("attemptNo", attemptNo)
                .addValue("providerId", command.providerId())
                .addValue("workerBuildId", command.workerBuildId())
                .addValue("converterVersion", command.converterVersion())
                .addValue("providerVersion", command.providerVersion())
                .addValue("configDigest", command.configDigest())
                .addValue("fencingToken", command.fencingToken())
                .addValue("leaseOwner", command.leaseOwner())
                .addValue("leaseSeconds", command.leaseSeconds());
            var keyHolder = new GeneratedKeyHolder();
            if (exact != null) exact.slot().assertOwned();
            jdbcTemplate.update("""
                INSERT INTO visualization_bim_lw_attempts (
                    job_id, attempt_no, provider_id, worker_build_id,
                    converter_version, provider_version, config_digest, status, lease_epoch,
                    fencing_token, lease_owner, lease_expires_at, started_at
                ) VALUES (
                    :jobId, :attemptNo, :providerId, :workerBuildId,
                    :converterVersion, :providerVersion, :configDigest, 'RUNNING', 1,
                    :fencingToken, :leaseOwner,
                    DATE_ADD(NOW(), INTERVAL :leaseSeconds SECOND), NOW()
                )
                """, parameters, keyHolder, new String[] {"id"});
            Number key = keyHolder.getKey();
            if (key == null) {
                throw new IllegalStateException("BIM-LW attempt ID was not returned");
            }
            int jobUpdated = updateStartedJob(
                command.jobId(),
                desiredTarget.targetGeneration(),
                policy
            );
            if (jobUpdated != 1) {
                throw new IllegalStateException("BIM-LW job lost its startable status");
            }
            if (exact != null) exact.slot().assertOwned();
            return Optional.of(
                new StartedAttempt(key.longValue(), attemptNo, 1L, temporary && !status.isNewTransaction())
            );
        };
        Optional<StartedAttempt> result = temporary ? temporaryTransactions.execute(work) : transactionTemplate.execute(work);
        return Objects.requireNonNull(
            result,
            "BIM-LW attempt transaction result"
        );
    }

    boolean claimPolicyAllows(long jobId, long projectId, String authenticatedNodeHandle) {
        if (macAssigned(projectId)) return false;
        if (isTemporaryProject(projectId)) {
            return temporaryPreview.assessJob(jobId, authenticatedNodeHandle, true, true)
                == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED;
        }
        if (!submissionEnabled) {
            return false;
        }
        ClaimPolicy policy = jdbcTemplate.queryForObject("""
            SELECT project_id, priority_class, request_origin, requested_by_user_id
            FROM visualization_bim_lw_jobs
            WHERE id = :jobId
            FOR UPDATE
            """, Map.of("jobId", jobId), (row, ignored) -> new ClaimPolicy(
                row.getLong("project_id"),
                row.getString("priority_class"),
                row.getString("request_origin"),
                nullableLong(row.getObject("requested_by_user_id"))
            ));
        if (policy == null) return false;
        if ("AUTO_NORMAL".equals(policy.priorityClass())
            && "AUTO".equals(policy.requestOrigin())) {
            List<Long> enabled = jdbcTemplate.query("""
                SELECT project_policy.project_id
                FROM visualization_bim_lw_global_automation_policy global_policy
                JOIN visualization_bim_lw_project_automation_policies project_policy
                  ON project_policy.project_id = :projectId
                WHERE global_policy.singleton_id = 1
                  AND global_policy.enabled = 1
                  AND project_policy.enabled = 1
                LIMIT 1
                FOR UPDATE
                """, Map.of("projectId", policy.projectId()),
                (row, ignored) -> row.getLong("project_id"));
            return enabled.size() == 1;
        }
        if (!"MANUAL_HIGH".equals(policy.priorityClass())
            || !"MANUAL".equals(policy.requestOrigin())
            || policy.requestedByUserId() == null) {
            return false;
        }
        List<Long> allowed = jdbcTemplate.query("""
            SELECT actor.id
            FROM core_users actor
            JOIN collab_project_members member
              ON member.user_id = actor.id
             AND member.project_id = :projectId
             AND member.member_type = 'INTERNAL'
             AND member.status = 'ACTIVE'
            JOIN core_user_project_roles user_role
              ON user_role.user_id = actor.id
             AND user_role.project_id = :projectId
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
            WHERE actor.id = :userId
              AND actor.status = 'ACTIVE'
              AND actor.deleted = 0
            LIMIT 1
            FOR UPDATE
            """, Map.of(
                "projectId", policy.projectId(),
                "userId", policy.requestedByUserId()
            ), (row, ignored) -> row.getLong("id"));
        return allowed.size() == 1;
    }

    private int updateStartedJob(
        long jobId,
        long targetGeneration,
        StartPolicy policy
    ) {
        Map<String, Object> parameters = Map.of(
            "jobId", jobId,
            "targetGeneration", targetGeneration
        );
        if (policy == StartPolicy.PENDING_ONLY) {
            return jdbcTemplate.update("""
                UPDATE visualization_bim_lw_jobs
                SET status = 'RUNNING', row_version = row_version + 1
                WHERE id = :jobId
                  AND target_generation = :targetGeneration
                  AND status = 'PENDING'
                """, parameters);
        }
        return jdbcTemplate.update("""
            UPDATE visualization_bim_lw_jobs
            SET status = 'RUNNING', row_version = row_version + 1
            WHERE id = :jobId
              AND target_generation = :targetGeneration
              AND status IN ('PENDING', 'READY', 'RETRYABLE_FAILED')
            """, parameters);
    }

    public PublicationResult publishVisualReady(PublishReadyCommand command) {
        return transactionTemplate.execute(status -> {
            PublicationIdentity identity = readPublicationIdentity(command.artifactSetId());
            return publishVisualReadyInTransaction(command, identity, null);
        });
    }

    public PublicationResult publishExactMacReady(PublishReadyCommand command, ExactPendingIdentity expected,
        BimLwV2AttemptClaim claim, BimLwV2AttemptOwnershipProbe slot) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(slot, "slot");
        if (macManualRoute == null || claim.jobId() != expected.jobId() || claim.attemptId() != command.expectedAttemptId()
            || claim.leaseEpoch() != command.leaseEpoch() || !claim.fencingToken().equals(command.fencingToken())
            || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("BIM-LW exact Mac publication scope is invalid");
        }
        slot.assertOwned();
        PublicationResult result = Objects.requireNonNull(transactionTemplate.execute(status -> {
            PublicationIdentity identity = readPublicationIdentity(command.artifactSetId());
            return publishVisualReadyInTransaction(command, identity, new MacPublication(expected, claim, slot));
        }), "READY publication");
        if (macManualRoute.readCommittedReady(expected, claim, result).isEmpty()) {
            throw new IllegalStateException("BIM-LW committed Mac READY could not be verified");
        }
        return result;
    }

    private boolean isAlreadyReadyPublication(PublicationIdentity identity) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets artifact
            JOIN visualization_bim_lw_jobs job ON job.id=artifact.job_id
            JOIN visualization_bim_lw_attempts attempt ON attempt.id=artifact.attempt_id AND attempt.job_id=job.id
            JOIN visualization_bim_lw_ready_pointers pointer ON pointer.current_artifact_set_id=artifact.id
            WHERE artifact.id=:artifactSetId AND artifact.job_id=:jobId AND artifact.attempt_id=:attemptId
              AND artifact.status='READY' AND job.status='READY' AND attempt.status='SUCCEEDED'
            """, Map.of("artifactSetId", identity.artifactSetId(), "jobId", identity.jobId(), "attemptId", identity.attemptId()), Integer.class);
        return count != null && count == 1;
    }

    private PublicationResult publishVisualReadyInTransaction(
        PublishReadyCommand command,
        PublicationIdentity identity,
        MacPublication mac
    ) {
        boolean temporary = isTemporaryProject(identity.targetScope().projectId());
        if (mac != null) {
            if (!macAssigned(identity.targetScope().projectId())
                || identity.jobId() != mac.expected().jobId() || identity.attemptId() != mac.claim().attemptId()
                || !mac.expected().matches(identity.targetScope())) {
                throw new IllegalStateException("BIM-LW Mac publication identity changed");
            }
        } else if ((temporary || macAssigned(identity.targetScope().projectId())) && !isAlreadyReadyPublication(identity)) {
            if (macAssigned(identity.targetScope().projectId())) throw new IllegalStateException("Exact Mac publication required");
            requireLegacyTemporaryPublication(identity);
        }
        CanonicalPublicationTarget canonical = lockCanonicalTargetScopeForPublication(
            identity.targetScope()
        );
        PublicationJobState job = lockPublicationJob(identity);
        if (mac != null && !mac.expected().matches(job)) {
            throw new IllegalStateException("BIM-LW Mac publication target changed");
        }
        verifyCanonicalPublicationTarget(canonical, job);
        verifyNewestPublicationTarget(job);
        PublicationAttemptState attempt = lockPublicationAttempt(identity);
        PublicationBatchState batch = lockPublicationBatch(identity);
        ArtifactSetState artifactSet = lockPublicationArtifactSet(identity);
        verifyPublicationIdentity(identity, job, attempt, artifactSet);
        verifyPublicationJobAndAttempt(job, attempt, artifactSet);
        verifyFence(attempt, command);
        Map<String, ArtifactSlotState> slots = lockArtifactSlotsAndStorageEvidence(
            job,
            batch,
            artifactSet
        );
        verifyProjection(artifactSet, slots);

        ReadyPointerState pointer = lockReadyPointer(artifactSet);
        List<OutboxBinding> existingOutbox = lockOutboxBindings(command);
        if (pointer != null && pointer.currentArtifactSetId() == artifactSet.id()) {
            if (!"READY".equals(artifactSet.artifactStatus())
                || !"SUCCEEDED".equals(attempt.status())
                || !"READY".equals(job.status())) {
                throw new IllegalStateException("BIM-LW READY pointer is internally inconsistent");
            }
            verifyExactOutboxBinding(existingOutbox, command, artifactSet);
            return new PublicationResult(
                pointer.id(),
                pointer.currentArtifactSetId(),
                pointer.previousArtifactSetId(),
                pointer.pointerEpoch()
            );
        }
        if (pointer != null
            && pointer.currentTargetGeneration() > job.targetGeneration()) {
            throw new IllegalStateException("Late BIM-LW target cannot replace current READY");
        }
        if (pointer != null
            && pointer.currentTargetGeneration() == job.targetGeneration()
            && pointer.currentAttemptNo() >= attempt.attemptNo()) {
            throw new IllegalStateException("Late BIM-LW attempt cannot replace current READY");
        }
        if (!isInitialReadyPublicationState(
            job.status(),
            attempt.status(),
            artifactSet.artifactStatus()
        )) {
            throw new IllegalStateException("BIM-LW publication is not in its validated state");
        }
        if (!existingOutbox.isEmpty()) {
            throw new IllegalStateException(
                "BIM-LW outbox already exists before READY publication"
            );
        }

        if (mac != null) {
            if (macManualRoute.inFlight(mac.expected(), mac.claim(), mac.slot())
                != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED) {
                throw new IllegalStateException("BIM-LW Mac publication authority is no longer valid");
            }
        } else if (temporary) {
            requireLegacyTemporaryPublication(identity);
        }

        int jobUpdated = jdbcTemplate.update("""
            UPDATE visualization_bim_lw_jobs
            SET status = 'READY', row_version = row_version + 1
            WHERE id = :jobId
              AND target_generation = :targetGeneration
              AND status = 'RUNNING'
            """, Map.of(
                "jobId", artifactSet.jobId(),
                "targetGeneration", job.targetGeneration()
            ));
        if (jobUpdated != 1) {
            throw new IllegalStateException("BIM-LW job lost its publishable target status");
        }

        int attemptUpdated = jdbcTemplate.update("""
            UPDATE visualization_bim_lw_attempts
            SET status = 'SUCCEEDED', finished_at = NOW(),
                lease_owner = NULL, lease_expires_at = NULL,
                detail_phase = 'PUBLISHING',
                progress_basis_points = 10000,
                progress_completed_units = progress_total_units,
                progress_loaded_bytes = progress_total_bytes,
                progress_observed_at = NOW(6),
                progress_row_version = progress_row_version + 1,
                progress_updated_at = NOW(6)
            WHERE id = :attemptId
              AND job_id = :jobId
              AND status = 'PUBLISHING'
              AND lease_epoch = :leaseEpoch
              AND fencing_token = :fencingToken
            """, Map.of(
                "attemptId", artifactSet.attemptId(),
                "jobId", artifactSet.jobId(),
                "leaseEpoch", command.leaseEpoch(),
                "fencingToken", command.fencingToken()
            ));
        if (attemptUpdated != 1) {
            throw new IllegalStateException("BIM-LW attempt fencing token lost its publication race");
        }

        int artifactUpdated = jdbcTemplate.update("""
            UPDATE visualization_bim_lw_artifact_sets
            SET status = 'READY', ready_at = NOW()
            WHERE id = :artifactSetId AND status = 'VALIDATING'
            """, Map.of("artifactSetId", artifactSet.id()));
        if (artifactUpdated != 1) {
            throw new IllegalStateException("BIM-LW artifact set publication lost its state race");
        }

        ReadyPointerState advanced = pointer == null
            ? insertReadyPointer(artifactSet, job, attempt)
            : advanceReadyPointer(pointer, artifactSet, job, attempt);
        insertOrVerifyOutbox(command, artifactSet, existingOutbox);
        return new PublicationResult(
            advanced.id(),
            advanced.currentArtifactSetId(),
            advanced.previousArtifactSetId(),
            advanced.pointerEpoch()
        );
    }

    private static boolean isInitialReadyPublicationState(
        String jobStatus,
        String attemptStatus,
        String artifactStatus
    ) {
        return "RUNNING".equals(jobStatus)
            && "PUBLISHING".equals(attemptStatus)
            && "VALIDATING".equals(artifactStatus);
    }

    private DesiredTargetState lockJob(long jobId) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT id, status, target_generation,
                       project_id, model_id, file_id, revision_id,
                       source_revision_object_id, source_object_version_id,
                       source_storage_object_id,
                       source_physical_object_version_id,
                       source_checksum, source_size_bytes, source_mime_type,
                       desired_profile, package_schema_version,
                       desired_worker_build_id,
                       desired_converter_version, desired_config_hash
                FROM visualization_bim_lw_jobs
                WHERE id = :jobId
                FOR UPDATE
                """, Map.of("jobId", jobId), (resultSet, rowNumber) -> new DesiredTargetState(
                    resultSet.getLong("id"),
                    resultSet.getString("status"),
                    resultSet.getLong("target_generation"),
                    resultSet.getString("desired_worker_build_id"),
                    resultSet.getString("desired_converter_version"),
                    resultSet.getString("desired_config_hash"),
                    resultSet.getString("package_schema_version"),
                    resultSet.getString("source_checksum"),
                    resultSet.getLong("source_size_bytes"),
                    resultSet.getString("source_mime_type"),
                    nullableLong(resultSet.getObject(
                        "source_storage_object_id"
                    )),
                    resultSet.getString(
                        "source_physical_object_version_id"
                    ),
                    new TargetScope(
                        resultSet.getLong("project_id"),
                        resultSet.getLong("model_id"),
                        resultSet.getLong("file_id"),
                        resultSet.getLong("revision_id"),
                        resultSet.getLong("source_revision_object_id"),
                        resultSet.getLong("source_object_version_id"),
                        resultSet.getString("desired_profile")
                    )
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException("BIM-LW job does not exist", exception);
        }
    }

    private Long findExistingTargetJob(MapSqlParameterSource parameters) {
        List<Long> rows = jdbcTemplate.queryForList("""
            SELECT id
            FROM visualization_bim_lw_jobs
            WHERE project_id = :projectId
              AND model_id = :modelId
              AND revision_id = :revisionId
              AND source_object_version_id = :sourceObjectVersionId
              AND desired_profile = :desiredProfile
              AND package_schema_version = :packageSchemaVersion
              AND desired_worker_build_id = :desiredWorkerBuildId
              AND desired_converter_version = :desiredConverterVersion
              AND desired_config_hash = :desiredConfigHash
              AND status <> 'SUPERSEDED'
            ORDER BY target_generation DESC
            LIMIT 1
            FOR UPDATE
            """, parameters, Long.class);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Long findExistingJobKey(MapSqlParameterSource parameters) {
        List<Long> rows = jdbcTemplate.queryForList("""
            SELECT id
            FROM visualization_bim_lw_jobs
            WHERE job_key = :jobKey
            FOR UPDATE
            """, parameters, Long.class);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void supersedeOlderTargets(CreateJobCommand command, long currentJobId) {
        var parameters = new MapSqlParameterSource()
            .addValue("projectId", command.projectId())
            .addValue("modelId", command.modelId())
            .addValue("revisionId", command.revisionId())
            .addValue("sourceObjectVersionId", command.sourceObjectVersionId())
            .addValue("desiredProfile", command.desiredProfile())
            .addValue("currentJobId", currentJobId);
        jdbcTemplate.update("""
            UPDATE visualization_bim_lw_attempts attempt
            JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
            SET attempt.status = 'SUPERSEDED',
                attempt.lease_owner = NULL,
                attempt.lease_expires_at = NULL,
                attempt.finished_at = COALESCE(attempt.finished_at, NOW()),
                attempt.failure_code = COALESCE(
                    attempt.failure_code, 'TARGET_SUPERSEDED'
                ),
                attempt.failure_message = COALESCE(
                    attempt.failure_message,
                    'Desired target was superseded by a newer generation'
                )
            WHERE job.project_id = :projectId
              AND job.model_id = :modelId
              AND job.revision_id = :revisionId
              AND job.source_object_version_id = :sourceObjectVersionId
              AND job.desired_profile = :desiredProfile
              AND job.id <> :currentJobId
              AND attempt.status IN (
                  'QUEUED', 'RUNNING', 'VALIDATING', 'PUBLISHING', 'OUTCOME_UNKNOWN'
              )
            """, parameters);
        jdbcTemplate.update("""
            UPDATE visualization_bim_lw_jobs
            SET status = 'SUPERSEDED', row_version = row_version + 1
            WHERE project_id = :projectId
              AND model_id = :modelId
              AND revision_id = :revisionId
              AND source_object_version_id = :sourceObjectVersionId
              AND desired_profile = :desiredProfile
              AND id <> :currentJobId
              AND status <> 'SUPERSEDED'
            """, parameters);
    }

    private static TargetScope targetScope(CreateJobCommand command) {
        return new TargetScope(
            command.projectId(),
            command.modelId(),
            command.fileId(),
            command.revisionId(),
            command.sourceRevisionObjectId(),
            command.sourceObjectVersionId(),
            command.desiredProfile()
        );
    }

    private static RetryTarget retryTarget(DesiredTargetState target) {
        TargetScope scope = target.targetScope();
        return new RetryTarget(
            target.jobId(),
            target.targetGeneration(),
            scope.projectId(),
            scope.modelId(),
            scope.fileId(),
            scope.revisionId(),
            scope.sourceRevisionObjectId(),
            scope.sourceObjectVersionId(),
            scope.desiredProfile(),
            target.packageSchemaVersion(),
            target.workerBuildId(),
            target.converterVersion(),
            target.configHash()
        );
    }

    private void requireLegacyTemporaryPublication(PublicationIdentity identity) {
        if (macAssigned(identity.targetScope().projectId())
            || (macManualRoute != null && macManualRoute.ownsJob(identity.targetScope().projectId(), identity.jobId()))
            || temporaryPreview.assessAttempt(identity.jobId(), identity.attemptId(), true)
                != BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED) {
            throw new IllegalStateException("Temporary preview publication authority is no longer valid");
        }
    }

    private PublicationIdentity readPublicationIdentity(long artifactSetId) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT artifact.id AS artifact_set_id,
                       artifact.job_id, artifact.attempt_id,
                       artifact.project_id, artifact.model_id, artifact.file_id,
                       artifact.revision_id, job.source_revision_object_id,
                       artifact.source_object_version_id, artifact.desired_profile
                FROM visualization_bim_lw_artifact_sets artifact
                JOIN visualization_bim_lw_jobs job ON job.id = artifact.job_id
                WHERE artifact.id = :artifactSetId
                """, Map.of("artifactSetId", artifactSetId), (resultSet, rowNumber) ->
                new PublicationIdentity(
                    resultSet.getLong("artifact_set_id"),
                    resultSet.getLong("job_id"),
                    resultSet.getLong("attempt_id"),
                    new TargetScope(
                        resultSet.getLong("project_id"),
                        resultSet.getLong("model_id"),
                        resultSet.getLong("file_id"),
                        resultSet.getLong("revision_id"),
                        resultSet.getLong("source_revision_object_id"),
                        resultSet.getLong("source_object_version_id"),
                        resultSet.getString("desired_profile")
                    )
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException("BIM-LW artifact set does not exist", exception);
        }
    }

    private TargetScope readJobTargetScope(long jobId) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT project_id, model_id, file_id, revision_id,
                       source_revision_object_id, source_object_version_id,
                       desired_profile
                FROM visualization_bim_lw_jobs
                WHERE id = :jobId
                """, Map.of("jobId", jobId), (resultSet, rowNumber) ->
                new TargetScope(
                    resultSet.getLong("project_id"),
                    resultSet.getLong("model_id"),
                    resultSet.getLong("file_id"),
                    resultSet.getLong("revision_id"),
                    resultSet.getLong("source_revision_object_id"),
                    resultSet.getLong("source_object_version_id"),
                    resultSet.getString("desired_profile")
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException("BIM-LW job does not exist", exception);
        }
    }

    private CanonicalPublicationTarget lockCanonicalTargetScopeForPublication(
        TargetScope scope
    ) {
        String locking = (isTemporaryProject(scope.projectId()) || macAssigned(scope.projectId()))
            ? " FOR UPDATE OF model, file, revision, source_binding, source_version, source_object"
            : " FOR UPDATE";
        try {
            return jdbcTemplate.queryForObject("""
                SELECT project.status AS project_status,
                       project.asset_status AS project_asset_status,
                       project.deleted AS project_deleted,
                       model.status AS model_status,
                       model.deleted AS model_deleted,
                       model.delete_token AS model_delete_token,
                       CASE WHEN model.archived_at IS NULL THEN 0 ELSE 1 END
                         AS model_archived,
                       model.published_revision_id AS model_published_revision_id,
                       file.deleted AS file_deleted,
                       file.delete_token AS file_delete_token,
                       CASE WHEN file.logical_quarantine_record_id IS NULL
                         THEN 0 ELSE 1 END AS file_quarantined,
                       file.process_status AS file_process_status,
                       file.source_state AS file_source_state,
                       file.current_revision_id AS file_current_revision_id,
                       revision.status AS revision_status,
                       revision.checksum AS revision_checksum,
                       revision.size_bytes AS revision_size_bytes,
                       revision.mime_type AS revision_mime_type,
                       source_binding.current_read AS source_binding_current_read,
                       CASE WHEN source_binding.retired_at IS NULL THEN 0 ELSE 1 END
                         AS source_binding_retired,
                       source_version.active AS source_version_active,
                       source_version.deleted AS source_version_deleted,
                       source_version.delete_token AS source_version_delete_token,
                       source_version.storage_state AS source_version_storage_state,
                       source_version.migration_status AS source_version_migration_status,
                       source_version.checksum AS source_version_checksum,
                       source_version.size_bytes AS source_version_size_bytes,
                       source_version.content_type AS source_version_mime_type,
                       source_object.id AS source_storage_object_id,
                       source_object.provider AS source_object_provider,
                       source_object.exact_source_pin AS source_object_version,
                       source_object.deleted AS source_object_deleted,
                       source_object.delete_token AS source_object_delete_token,
                       source_object.storage_state AS source_object_storage_state,
                       source_object.migration_status AS source_object_migration_status,
                       source_object.checksum AS source_object_checksum,
                       source_object.size_bytes AS source_object_size_bytes,
                       source_object.content_type AS source_object_mime_type
                FROM core_projects project
                JOIN data_model_integrations model
                  ON model.project_id = project.id
                JOIN data_file_resources file
                  ON file.project_id = model.project_id
                 AND file.id = model.model_file_id
                JOIN data_file_revisions revision
                  ON revision.project_id = file.project_id
                 AND revision.file_id = file.id
                JOIN data_file_revision_objects source_binding
                  ON source_binding.project_id = file.project_id
                 AND source_binding.file_id = file.id
                 AND source_binding.revision_id = revision.id
                JOIN data_file_object_versions source_version
                  ON source_version.file_id = file.id
                 AND source_version.id = source_binding.object_version_id
                JOIN data_storage_objects source_object
                  ON source_object.id = source_version.storage_object_id
                WHERE project.id = :projectId
                  AND model.id = :modelId
                  AND model.model_file_id = :fileId
                  AND file.id = :fileId
                  AND revision.id = :revisionId
                  AND source_binding.revision_id = :revisionId
                  AND source_binding.object_version_id = :sourceObjectVersionId
                  AND source_binding.id = :sourceRevisionObjectId
                  AND source_version.id = :sourceObjectVersionId
                """ + locking, Map.of(
                    "projectId", scope.projectId(),
                    "modelId", scope.modelId(),
                    "fileId", scope.fileId(),
                    "revisionId", scope.revisionId(),
                    "sourceObjectVersionId", scope.sourceObjectVersionId(),
                    "sourceRevisionObjectId", scope.sourceRevisionObjectId()
                ), (row, rowNumber) -> new CanonicalPublicationTarget(
                    row.getString("project_status"),
                    row.getString("project_asset_status"),
                    row.getInt("project_deleted"),
                    row.getString("model_status"),
                    row.getInt("model_deleted"),
                    row.getLong("model_delete_token"),
                    row.getInt("model_archived"),
                    nullableLong(row.getObject("model_published_revision_id")),
                    row.getInt("file_deleted"),
                    row.getLong("file_delete_token"),
                    row.getInt("file_quarantined"),
                    row.getString("file_process_status"),
                    row.getString("file_source_state"),
                    nullableLong(row.getObject("file_current_revision_id")),
                    row.getString("revision_status"),
                    row.getString("revision_checksum"),
                    nullableLong(row.getObject("revision_size_bytes")),
                    row.getString("revision_mime_type"),
                    row.getInt("source_binding_current_read"),
                    row.getInt("source_binding_retired"),
                    row.getInt("source_version_active"),
                    row.getInt("source_version_deleted"),
                    row.getLong("source_version_delete_token"),
                    row.getString("source_version_storage_state"),
                    row.getString("source_version_migration_status"),
                    row.getString("source_version_checksum"),
                    nullableLong(row.getObject("source_version_size_bytes")),
                    row.getString("source_version_mime_type"),
                    row.getLong("source_storage_object_id"),
                    row.getString("source_object_provider"),
                    row.getString("source_object_version"),
                    row.getInt("source_object_deleted"),
                    row.getLong("source_object_delete_token"),
                    row.getString("source_object_storage_state"),
                    row.getString("source_object_migration_status"),
                    row.getString("source_object_checksum"),
                    nullableLong(row.getObject("source_object_size_bytes")),
                    row.getString("source_object_mime_type")
                ));
        } catch (EmptyResultDataAccessException error) {
            throw new IllegalStateException(
                "BIM-LW canonical publication target does not exist",
                error
            );
        }
    }

    private void verifyCanonicalPublicationTarget(
        CanonicalPublicationTarget canonical,
        PublicationJobState job
    ) {
        if (!"ACTIVE".equals(canonical.projectStatus())
            || !"ACTIVE".equals(canonical.projectAssetStatus())
            || canonical.projectDeleted() != 0) {
            throw new IllegalStateException(
                "BIM-LW canonical project is no longer active"
            );
        }
        long revisionId = job.targetScope().revisionId();
        if (!"PUBLISHED".equals(canonical.modelStatus())
            || canonical.modelDeleted() != 0
            || canonical.modelDeleteToken() != 0L
            || canonical.modelArchived() != 0
            || canonical.modelPublishedRevisionId() == null
            || canonical.modelPublishedRevisionId() != revisionId) {
            throw new IllegalStateException(
                "BIM-LW canonical model lifecycle or published revision changed"
            );
        }
        String fileStatus = normalizeStatus(canonical.fileProcessStatus());
        if (canonical.fileDeleted() != 0
            || canonical.fileDeleteToken() != 0L
            || canonical.fileQuarantined() != 0
            || !"SOURCE_ACTIVE".equals(canonical.fileSourceState())
            || Set.of(
                "ARCHIVED", "QUARANTINED", "DELETED",
                "DELETE_REQUESTED", "PENDING_DELETE"
            ).contains(fileStatus)) {
            throw new IllegalStateException(
                "BIM-LW canonical file lifecycle is no longer active"
            );
        }
        if (canonical.fileCurrentRevisionId() == null
            || canonical.fileCurrentRevisionId() != revisionId) {
            throw new IllegalStateException(
                "BIM-LW canonical file revision is no longer current"
            );
        }
        if (!"READY".equals(canonical.revisionStatus())) {
            throw new IllegalStateException(
                "BIM-LW canonical revision is no longer READY"
            );
        }
        if (canonical.sourceBindingCurrentRead() != 1
            || canonical.sourceBindingRetired() != 0) {
            throw new IllegalStateException(
                "BIM-LW canonical source binding is no longer current"
            );
        }
        if (canonical.sourceVersionActive() != 1
            || canonical.sourceVersionDeleted() != 0
            || canonical.sourceVersionDeleteToken() != 0L
            || !"OBJECT_STORED".equals(canonical.sourceVersionStorageState())
            || !isMigrationReady(canonical.sourceVersionMigrationStatus())) {
            throw new IllegalStateException(
                "BIM-LW canonical source object version is not active and ready"
            );
        }
        if (!"MINIO".equals(canonical.sourceObjectProvider())
            || canonical.sourceObjectVersion() == null
            || canonical.sourceObjectVersion().isBlank()
            || canonical.sourceObjectDeleted() != 0
            || canonical.sourceObjectDeleteToken() != 0L
            || !"OBJECT_STORED".equals(canonical.sourceObjectStorageState())
            || !isMigrationReady(canonical.sourceObjectMigrationStatus())) {
            throw new IllegalStateException(
                "BIM-LW canonical physical source object is not exact MinIO evidence"
            );
        }
        if (job.sourceStorageObjectId() == null
            || job.sourceStorageObjectId() <= 0L
            || job.sourcePhysicalObjectVersionId() == null
            || job.sourcePhysicalObjectVersionId().isBlank()) {
            throw new IllegalStateException(
                "BIM-LW job has no frozen physical source binding"
            );
        }
        if (canonical.sourceStorageObjectId() != job.sourceStorageObjectId()
            || !Objects.equals(
                canonical.sourceObjectVersion(),
                job.sourcePhysicalObjectVersionId()
            )) {
            throw new IllegalStateException(
                "BIM-LW canonical physical source binding drifted"
            );
        }
        String expectedChecksum = normalizeChecksum(job.sourceChecksum());
        long expectedSize = job.sourceSizeBytes();
        String expectedMimeType = normalizeMimeType(job.sourceMimeType());
        boolean metadataExact = expectedChecksum != null
            && expectedMimeType != null
            && expectedChecksum.equals(normalizeChecksum(canonical.revisionChecksum()))
            && expectedChecksum.equals(normalizeChecksum(canonical.sourceVersionChecksum()))
            && expectedChecksum.equals(normalizeChecksum(canonical.sourceObjectChecksum()))
            && canonical.revisionSizeBytes() != null
            && canonical.sourceVersionSizeBytes() != null
            && canonical.sourceObjectSizeBytes() != null
            && canonical.revisionSizeBytes() == expectedSize
            && canonical.sourceVersionSizeBytes() == expectedSize
            && canonical.sourceObjectSizeBytes() == expectedSize
            && expectedMimeType.equals(normalizeMimeType(canonical.revisionMimeType()))
            && expectedMimeType.equals(normalizeMimeType(canonical.sourceVersionMimeType()))
            && expectedMimeType.equals(normalizeMimeType(canonical.sourceObjectMimeType()));
        if (!metadataExact) {
            throw new IllegalStateException(
                "BIM-LW canonical revision, version, or object metadata differs from the job"
            );
        }
    }

    private static boolean isMigrationReady(String status) {
        return "COMPLETED".equals(status) || "NOT_REQUIRED".equals(status);
    }

    private static CanonicalPhysicalSource canonicalPhysicalSource(
        CanonicalPublicationTarget canonical
    ) {
        return new CanonicalPhysicalSource(
            canonical.sourceStorageObjectId(),
            canonical.sourceObjectVersion()
        );
    }

    private static PublicationJobState publicationJobState(
        CreateJobCommand command,
        CanonicalPhysicalSource physicalSource
    ) {
        return new PublicationJobState(
            0L,
            "PENDING",
            0L,
            command.sourceChecksum(),
            command.sourceSizeBytes(),
            command.sourceMimeType(),
            physicalSource.storageObjectId(),
            physicalSource.physicalObjectVersionId(),
            command.desiredWorkerBuildId(),
            command.desiredConverterVersion(),
            command.desiredConfigHash(),
            targetScope(command)
        );
    }

    private static PublicationJobState publicationJobState(
        DesiredTargetState target
    ) {
        if (!BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(
            target.packageSchemaVersion()
        )) {
            throw new IllegalStateException(
                "BIM-LW attempt requires the exact-source V3 manifest"
            );
        }
        return new PublicationJobState(
            target.jobId(),
            target.status(),
            target.targetGeneration(),
            target.sourceChecksum(),
            target.sourceSizeBytes(),
            target.sourceMimeType(),
            target.sourceStorageObjectId(),
            target.sourcePhysicalObjectVersionId(),
            target.workerBuildId(),
            target.converterVersion(),
            target.configHash(),
            target.targetScope()
        );
    }

    private static String normalizeStatus(String status) {
        return status == null
            ? ""
            : status.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static String normalizeChecksum(String checksum) {
        if (checksum == null || checksum.isBlank()) {
            return null;
        }
        return checksum.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static String normalizeMimeType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String normalized = contentType.trim().toLowerCase(java.util.Locale.ROOT);
        int parameter = normalized.indexOf(';');
        String mediaType = parameter < 0
            ? normalized
            : normalized.substring(0, parameter).trim();
        return mediaType.isBlank() ? null : mediaType;
    }

    private void verifyNewestPublicationTarget(PublicationJobState job) {
        TargetScope scope = job.targetScope();
        List<NewestPublicationTarget> rows = jdbcTemplate.query("""
            SELECT id, target_generation
            FROM visualization_bim_lw_jobs
            WHERE project_id = :projectId
              AND model_id = :modelId
              AND revision_id = :revisionId
              AND source_object_version_id = :sourceObjectVersionId
              AND desired_profile = :desiredProfile
            ORDER BY target_generation DESC, id DESC
            LIMIT 1
            FOR UPDATE
            """, Map.of(
                "projectId", scope.projectId(),
                "modelId", scope.modelId(),
                "revisionId", scope.revisionId(),
                "sourceObjectVersionId", scope.sourceObjectVersionId(),
                "desiredProfile", scope.desiredProfile()
            ), (row, rowNumber) -> new NewestPublicationTarget(
                row.getLong("id"),
                row.getLong("target_generation")
            ));
        if (rows.size() != 1
            || rows.get(0).jobId() != job.id()
            || rows.get(0).targetGeneration() != job.targetGeneration()) {
            throw new IllegalStateException(
                "BIM-LW publication target was superseded"
            );
        }
    }

    private void verifyPublicationIdentity(
        PublicationIdentity identity,
        PublicationJobState job,
        PublicationAttemptState attempt,
        ArtifactSetState artifactSet
    ) {
        boolean exact = identity.jobId() == job.id()
            && identity.attemptId() == attempt.id()
            && identity.artifactSetId() == artifactSet.id()
            && identity.targetScope().equals(job.targetScope())
            && artifactSet.jobId() == job.id()
            && artifactSet.attemptId() == attempt.id()
            && attempt.jobId() == job.id()
            && artifactSet.projectId() == job.targetScope().projectId()
            && artifactSet.modelId() == job.targetScope().modelId()
            && artifactSet.fileId() == job.targetScope().fileId()
            && artifactSet.revisionId() == job.targetScope().revisionId()
            && artifactSet.sourceObjectVersionId()
                == job.targetScope().sourceObjectVersionId()
            && job.sourceStorageObjectId() != null
            && job.sourceStorageObjectId() > 0L
            && artifactSet.sourceStorageObjectId() != null
            && artifactSet.sourceStorageObjectId().equals(
                job.sourceStorageObjectId()
            )
            && job.sourcePhysicalObjectVersionId() != null
            && !job.sourcePhysicalObjectVersionId().isBlank()
            && Objects.equals(
                artifactSet.sourcePhysicalObjectVersionId(),
                job.sourcePhysicalObjectVersionId()
            )
            && Objects.equals(
                artifactSet.desiredProfile(), job.targetScope().desiredProfile()
            );
        if (!exact) {
            throw new IllegalStateException("BIM-LW publication identity changed while locking");
        }
    }

    private void verifyPublicationJobAndAttempt(
        PublicationJobState job,
        PublicationAttemptState attempt,
        ArtifactSetState artifactSet
    ) {
        boolean targetMatches = Objects.equals(
                job.desiredWorkerBuildId(), attempt.workerBuildId()
            )
            && Objects.equals(
                job.desiredConverterVersion(), attempt.converterVersion()
            )
            && Objects.equals(job.desiredConfigHash(), attempt.configDigest());
        if (!targetMatches) {
            throw new IllegalStateException(
                "BIM-LW attempt execution target differs from the desired job target"
            );
        }
        boolean newPublication = isInitialReadyPublicationState(
            job.status(), attempt.status(), artifactSet.artifactStatus()
        );
        boolean exactRetryCandidate = "READY".equals(job.status())
            && "SUCCEEDED".equals(attempt.status())
            && "READY".equals(artifactSet.artifactStatus());
        if (!newPublication && !exactRetryCandidate) {
            if ("RUNNING".equals(job.status())
                && "PUBLISHING".equals(attempt.status())) {
                throw new IllegalStateException(
                    "BIM-LW publication is not in its validated state"
                );
            }
            throw new IllegalStateException("BIM-LW job or attempt is not publishable");
        }
    }

    private void verifyJobIdentity(
        long jobId,
        CreateJobCommand command,
        CanonicalPhysicalSource physicalSource
    ) {
        try {
            JobIdentityState persisted = jdbcTemplate.queryForObject("""
                SELECT project_id, model_id, file_id, revision_id,
                       source_revision_object_id, source_object_version_id,
                       source_storage_object_id,
                       source_physical_object_version_id,
                       desired_profile, package_schema_version,
                       desired_worker_build_id, desired_converter_version, desired_config_hash,
                       source_checksum, source_size_bytes, source_mime_type
                FROM visualization_bim_lw_jobs
                WHERE id = :jobId
                """, Map.of("jobId", jobId), (resultSet, rowNumber) -> new JobIdentityState(
                    resultSet.getLong("project_id"),
                    resultSet.getLong("model_id"),
                    resultSet.getLong("file_id"),
                    resultSet.getLong("revision_id"),
                    resultSet.getLong("source_revision_object_id"),
                    resultSet.getLong("source_object_version_id"),
                    nullableLong(resultSet.getObject("source_storage_object_id")),
                    resultSet.getString("source_physical_object_version_id"),
                    resultSet.getString("desired_profile"),
                    resultSet.getString("package_schema_version"),
                    resultSet.getString("desired_worker_build_id"),
                    resultSet.getString("desired_converter_version"),
                    resultSet.getString("desired_config_hash"),
                    resultSet.getString("source_checksum"),
                    resultSet.getLong("source_size_bytes"),
                    resultSet.getString("source_mime_type")
                ));
            JobIdentityState requested = new JobIdentityState(
                command.projectId(),
                command.modelId(),
                command.fileId(),
                command.revisionId(),
                command.sourceRevisionObjectId(),
                command.sourceObjectVersionId(),
                physicalSource.storageObjectId(),
                physicalSource.physicalObjectVersionId(),
                command.desiredProfile(),
                command.packageSchemaVersion(),
                command.desiredWorkerBuildId(),
                command.desiredConverterVersion(),
                command.desiredConfigHash(),
                command.sourceChecksum(),
                command.sourceSizeBytes(),
                command.sourceMimeType()
            );
            if (!persisted.equals(requested)) {
                throw new IllegalStateException(
                    "BIM-LW job key or desired target is bound to another source"
                );
            }
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException("BIM-LW job does not exist", exception);
        }
    }

    private void verifyDesiredAttemptTarget(
        DesiredTargetState desiredTarget,
        StartAttemptCommand command
    ) {
        validateDesiredTarget(
            command.workerBuildId(),
            command.converterVersion(),
            command.configDigest()
        );
        if (!Objects.equals(desiredTarget.workerBuildId(), command.workerBuildId())
            || !Objects.equals(desiredTarget.converterVersion(), command.converterVersion())
            || !Objects.equals(desiredTarget.configHash(), command.configDigest())) {
            throw new IllegalStateException(
                "BIM-LW attempt execution target differs from the desired job target"
            );
        }
    }

    private static void validateDesiredTarget(
        String workerBuildId,
        String converterVersion,
        String configHash
    ) {
        if (workerBuildId == null || workerBuildId.isBlank()) {
            throw new IllegalArgumentException("BIM-LW desired worker build must not be blank");
        }
        if (converterVersion == null || converterVersion.isBlank()) {
            throw new IllegalArgumentException("BIM-LW desired converter version must not be blank");
        }
        if (configHash == null || !configHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("BIM-LW desired config hash must be lowercase SHA-256");
        }
    }

    private PublicationJobState lockPublicationJob(PublicationIdentity identity) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT id, status, target_generation,
                       project_id, model_id, file_id, revision_id,
                       source_revision_object_id, source_object_version_id,
                       source_storage_object_id,
                       source_physical_object_version_id,
                       desired_profile, source_checksum, source_size_bytes,
                       source_mime_type,
                       desired_worker_build_id, desired_converter_version,
                       desired_config_hash
                FROM visualization_bim_lw_jobs
                WHERE id = :jobId
                FOR UPDATE
                """, Map.of("jobId", identity.jobId()), (row, rowNumber) ->
                new PublicationJobState(
                    row.getLong("id"),
                    row.getString("status"),
                    row.getLong("target_generation"),
                    row.getString("source_checksum"),
                    row.getLong("source_size_bytes"),
                    row.getString("source_mime_type"),
                    nullableLong(row.getObject("source_storage_object_id")),
                    row.getString("source_physical_object_version_id"),
                    row.getString("desired_worker_build_id"),
                    row.getString("desired_converter_version"),
                    row.getString("desired_config_hash"),
                    new TargetScope(
                        row.getLong("project_id"),
                        row.getLong("model_id"),
                        row.getLong("file_id"),
                        row.getLong("revision_id"),
                        row.getLong("source_revision_object_id"),
                        row.getLong("source_object_version_id"),
                        row.getString("desired_profile")
                    )
                ));
        } catch (EmptyResultDataAccessException error) {
            throw new IllegalStateException("BIM-LW publication job does not exist", error);
        }
    }

    private PublicationAttemptState lockPublicationAttempt(PublicationIdentity identity) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT id, job_id, attempt_no, status,
                       worker_build_id, converter_version, config_digest,
                       lease_epoch, fencing_token,
                       CASE WHEN lease_expires_at > NOW() THEN 1 ELSE 0 END AS lease_valid
                FROM visualization_bim_lw_attempts
                WHERE id = :attemptId
                FOR UPDATE
                """, Map.of("attemptId", identity.attemptId()), (row, rowNumber) ->
                new PublicationAttemptState(
                    row.getLong("id"),
                    row.getLong("job_id"),
                    row.getInt("attempt_no"),
                    row.getString("status"),
                    row.getString("worker_build_id"),
                    row.getString("converter_version"),
                    row.getString("config_digest"),
                    row.getLong("lease_epoch"),
                    row.getString("fencing_token"),
                    row.getInt("lease_valid")
                ));
        } catch (EmptyResultDataAccessException error) {
            throw new IllegalStateException("BIM-LW publication attempt does not exist", error);
        }
    }

    private PublicationBatchState lockPublicationBatch(PublicationIdentity identity) {
        List<PublicationBatchState> rows = jdbcTemplate.query("""
            SELECT attempt_id, job_id, batch_handle, attempt_handle,
                   idempotency_key, batch_digest
            FROM visualization_bim_lw_attempt_artifact_batches
            WHERE attempt_id = :attemptId
            FOR UPDATE
            """, Map.of("attemptId", identity.attemptId()), (row, rowNumber) ->
            new PublicationBatchState(
                row.getLong("attempt_id"),
                row.getLong("job_id"),
                row.getString("batch_handle"),
                row.getString("attempt_handle"),
                row.getString("idempotency_key"),
                row.getString("batch_digest")
            ));
        if (rows.size() != 1) {
            throw new IllegalStateException("BIM-LW publication batch is missing or duplicated");
        }
        PublicationBatchState batch = rows.get(0);
        boolean exact = batch.attemptId() == identity.attemptId()
            && batch.jobId() == identity.jobId()
            && batch.batchHandle().matches("bimbatch_[0-9a-f]{64}")
            && batch.attemptHandle().matches("bimattempt_[0-9a-f]{64}")
            && batch.idempotencyKey().matches("bimcmd_[0-9a-f]{64}")
            && batch.batchDigest().matches("[0-9a-f]{64}")
            && batch.batchHandle().substring("bimbatch_".length())
                .equals(batch.batchDigest());
        if (!exact) {
            throw new IllegalStateException("BIM-LW publication batch binding differs");
        }
        return batch;
    }

    private ArtifactSetState lockPublicationArtifactSet(PublicationIdentity identity) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT id, job_id, attempt_id,
                       project_id, model_id, file_id, revision_id,
                       source_object_version_id, source_storage_object_id,
                       source_physical_object_version_id, desired_profile,
                       artifact_set_digest, status AS artifact_status,
                       manifest_storage_object_id, manifest_checksum,
                       manifest_size_bytes, manifest_content_type
                FROM visualization_bim_lw_artifact_sets
                WHERE id = :artifactSetId
                FOR UPDATE
                """, Map.of("artifactSetId", identity.artifactSetId()), (row, rowNumber) ->
                new ArtifactSetState(
                    row.getLong("id"),
                    row.getLong("job_id"),
                    row.getLong("attempt_id"),
                    row.getLong("project_id"),
                    row.getLong("model_id"),
                    row.getLong("file_id"),
                    row.getLong("revision_id"),
                    row.getLong("source_object_version_id"),
                    nullableLong(row.getObject("source_storage_object_id")),
                    row.getString("source_physical_object_version_id"),
                    row.getString("desired_profile"),
                    row.getString("artifact_set_digest"),
                    row.getString("artifact_status"),
                    row.getLong("manifest_storage_object_id"),
                    row.getString("manifest_checksum"),
                    row.getLong("manifest_size_bytes"),
                    row.getString("manifest_content_type")
                ));
        } catch (EmptyResultDataAccessException error) {
            throw new IllegalStateException("BIM-LW artifact set does not exist", error);
        }
    }

    private void verifyFence(PublicationAttemptState state, PublishReadyCommand command) {
        if (state.id() != command.expectedAttemptId()
            || state.leaseEpoch() != command.leaseEpoch()
            || !Objects.equals(state.fencingToken(), command.fencingToken())) {
            throw new IllegalStateException("BIM-LW publication fence does not match");
        }
        if (!"SUCCEEDED".equals(state.status()) && state.leaseValid() != 1) {
            throw new IllegalStateException("BIM-LW publication lease expired");
        }
    }

    private Map<String, ArtifactSlotState> lockArtifactSlotsAndStorageEvidence(
        PublicationJobState job,
        PublicationBatchState batch,
        ArtifactSetState artifactSet
    ) {
        CanonicalSourceEvidence source = lockCanonicalSourceEvidence(job, artifactSet);
        verifyCanonicalSource(job, artifactSet, source);

        List<ArtifactSlotState> rows = jdbcTemplate.query("""
            SELECT id, slot_code, storage_object_id, checksum, size_bytes,
                   content_type, verification_status
            FROM visualization_bim_lw_artifact_slots
            WHERE artifact_set_id = :artifactSetId
            ORDER BY slot_code, id
            FOR UPDATE
            """, Map.of("artifactSetId", artifactSet.id()), (row, rowNumber) ->
            new ArtifactSlotState(
                row.getLong("id"),
                row.getString("slot_code"),
                row.getLong("storage_object_id"),
                row.getString("checksum"),
                row.getLong("size_bytes"),
                row.getString("content_type"),
                row.getString("verification_status")
            ));
        Map<String, ArtifactSlotState> slots;
        try {
            slots = rows.stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                    ArtifactSlotState::slotCode,
                    row -> row
                )
            );
        } catch (IllegalStateException duplicate) {
            throw new IllegalStateException(
                "BIM-LW artifact set contains duplicate slots",
                duplicate
            );
        }
        if (!slots.keySet().equals(REQUIRED_ARTIFACT_SLOTS)) {
            throw new IllegalStateException("BIM-LW artifact set must contain exactly eight slots");
        }

        HashSet<Long> objectIds = new HashSet<>();
        objectIds.add(artifactSet.manifestStorageObjectId());
        slots.values().forEach(slot -> objectIds.add(slot.storageObjectId()));
        if (objectIds.size() != 9) {
            throw new IllegalStateException(
                "BIM-LW manifest and business slots must use nine distinct objects"
            );
        }
        List<Long> orderedObjectIds = objectIds.stream().sorted().toList();
        List<ArtifactStorageEvidence> storedRows = jdbcTemplate.query("""
            SELECT id, provider, object_version,
                   source_provider, source_uri_digest, source_path_digest,
                   deleted, storage_state, migration_status,
                   checksum, content_type, size_bytes
            FROM data_storage_objects
            WHERE id IN (:storageObjectIds)
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource()
                .addValue("storageObjectIds", orderedObjectIds), (row, rowNumber) ->
                new ArtifactStorageEvidence(
                    row.getLong("id"),
                    row.getString("provider"),
                    row.getString("object_version"),
                    row.getString("source_provider"),
                    row.getString("source_uri_digest"),
                    row.getString("source_path_digest"),
                    row.getInt("deleted"),
                    row.getString("storage_state"),
                    row.getString("migration_status"),
                    row.getString("checksum"),
                    row.getString("content_type"),
                    nullableLong(row.getObject("size_bytes"))
                ));
        Map<Long, ArtifactStorageEvidence> evidence = new HashMap<>();
        for (ArtifactStorageEvidence row : storedRows) {
            if (evidence.put(row.id(), row) != null) {
                throw new IllegalStateException("BIM-LW artifact evidence contains duplicate objects");
            }
        }
        if (evidence.size() != 9 || !evidence.keySet().equals(objectIds)) {
            throw new IllegalStateException("BIM-LW artifact evidence must resolve exactly nine objects");
        }

        String sourceUriDigest = publicationBatchSourceDigest(batch);
        verifyArtifactObject(
            "MANIFEST",
            artifactSet.manifestChecksum(),
            artifactSet.manifestSizeBytes(),
            artifactSet.manifestContentType(),
            sourceUriDigest,
            publicationSlotPathDigest(batch, "MANIFEST"),
            evidence.get(artifactSet.manifestStorageObjectId())
        );
        for (ArtifactSlotState slot : slots.values()) {
            if (!"VERIFIED".equals(slot.verificationStatus())) {
                throw new IllegalStateException("BIM-LW artifact slot is not verified");
            }
            verifyArtifactObject(
                slot.slotCode(),
                slot.checksum(),
                slot.sizeBytes(),
                slot.contentType(),
                sourceUriDigest,
                publicationSlotPathDigest(batch, slot.slotCode()),
                evidence.get(slot.storageObjectId())
            );
        }
        return slots;
    }

    private CanonicalSourceEvidence lockCanonicalSourceEvidence(
        PublicationJobState job,
        ArtifactSetState artifactSet
    ) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT source_version.active AS source_active,
                       source_version.deleted AS source_version_deleted,
                       source_version.storage_state AS source_version_state,
                       source_version.migration_status AS source_version_migration_status,
                       source_version.checksum AS source_version_checksum,
                       source_version.size_bytes AS source_version_size,
                       source_object.id AS source_storage_object_id,
                       source_object.exact_source_pin AS source_physical_object_version_id,
                       source_object.provider AS source_provider,
                       source_object.deleted AS source_object_deleted,
                       source_object.storage_state AS source_object_state,
                       source_object.migration_status AS source_object_migration_status,
                       source_object.checksum AS source_object_checksum,
                       source_object.size_bytes AS source_object_size
                FROM data_file_object_versions source_version
                JOIN data_storage_objects source_object
                  ON source_object.id = source_version.storage_object_id
                WHERE source_version.file_id = :fileId
                  AND source_version.id = :sourceObjectVersionId
                FOR UPDATE
                """, Map.of(
                    "fileId", artifactSet.fileId(),
                    "sourceObjectVersionId", artifactSet.sourceObjectVersionId()
                ), (row, rowNumber) -> new CanonicalSourceEvidence(
                    row.getInt("source_active"),
                    row.getInt("source_version_deleted"),
                    row.getString("source_version_state"),
                    row.getString("source_version_migration_status"),
                    row.getString("source_version_checksum"),
                    nullableLong(row.getObject("source_version_size")),
                    row.getLong("source_storage_object_id"),
                    row.getString("source_physical_object_version_id"),
                    row.getString("source_provider"),
                    row.getInt("source_object_deleted"),
                    row.getString("source_object_state"),
                    row.getString("source_object_migration_status"),
                    row.getString("source_object_checksum"),
                    nullableLong(row.getObject("source_object_size"))
                ));
        } catch (EmptyResultDataAccessException error) {
            throw new IllegalStateException("BIM-LW canonical source evidence is missing", error);
        }
    }

    private void verifyCanonicalSource(
        PublicationJobState job,
        ArtifactSetState artifactSet,
        CanonicalSourceEvidence source
    ) {
        boolean valid = source.active() == 1
            && source.versionDeleted() == 0
            && source.objectDeleted() == 0
            && "OBJECT_STORED".equals(source.versionState())
            && isMigrationReady(source.versionMigrationStatus())
            && "MINIO".equals(source.provider())
            && "OBJECT_STORED".equals(source.objectState())
            && isMigrationReady(source.objectMigrationStatus())
            && job.sourceStorageObjectId() != null
            && job.sourceStorageObjectId() > 0L
            && artifactSet.sourceStorageObjectId() != null
            && artifactSet.sourceStorageObjectId().equals(
                job.sourceStorageObjectId()
            )
            && source.storageObjectId() == job.sourceStorageObjectId()
            && job.sourcePhysicalObjectVersionId() != null
            && !job.sourcePhysicalObjectVersionId().isBlank()
            && artifactSet.sourcePhysicalObjectVersionId() != null
            && !artifactSet.sourcePhysicalObjectVersionId().isBlank()
            && Objects.equals(
                artifactSet.sourcePhysicalObjectVersionId(),
                job.sourcePhysicalObjectVersionId()
            )
            && Objects.equals(
                source.physicalObjectVersionId(),
                job.sourcePhysicalObjectVersionId()
            )
            && Objects.equals(job.sourceChecksum(), source.versionChecksum())
            && Objects.equals(job.sourceChecksum(), source.objectChecksum())
            && source.versionSize() != null
            && source.objectSize() != null
            && job.sourceSizeBytes() == source.versionSize()
            && job.sourceSizeBytes() == source.objectSize();
        if (!valid) {
            throw new IllegalStateException("BIM-LW canonical source is not an exact MinIO object");
        }
    }

    private void verifyArtifactObject(
        String slotCode,
        String checksum,
        long sizeBytes,
        String contentType,
        String sourceUriDigest,
        String sourcePathDigest,
        ArtifactStorageEvidence object
    ) {
        boolean valid = object != null
            && "MINIO".equals(object.provider())
            && object.objectVersion() != null
            && !object.objectVersion().isBlank()
            && "BIM_LW_ARTIFACT".equals(object.sourceProvider())
            && Objects.equals(sourceUriDigest, object.sourceUriDigest())
            && Objects.equals(sourcePathDigest, object.sourcePathDigest())
            && object.deleted() == 0
            && "OBJECT_STORED".equals(object.storageState())
            && "COMPLETED".equals(object.migrationStatus())
            && Objects.equals(checksum, object.checksum())
            && Objects.equals(contentType, object.contentType())
            && object.sizeBytes() != null
            && sizeBytes == object.sizeBytes();
        if (!valid) {
            throw new IllegalStateException(
                "BIM-LW " + slotCode + " storage evidence is not exact and completed"
            );
        }
    }

    private static String publicationBatchSourceDigest(PublicationBatchState batch) {
        return sha256("BIM_LW_ARTIFACT_V2_BATCH\u0000"
            + batch.batchHandle()
            + "\u0000"
            + batch.attemptHandle());
    }

    private static String publicationSlotPathDigest(
        PublicationBatchState batch,
        String slotCode
    ) {
        return sha256("BIM_LW_ARTIFACT_V2_SLOT\u0000"
            + batch.batchHandle()
            + "\u0000"
            + batch.attemptHandle()
            + "\u0000"
            + slotCode
            + "\u0000"
            + batch.idempotencyKey());
    }

    private static String sha256(String material) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    material.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private void verifyProjection(
        ArtifactSetState artifactSet,
        Map<String, ArtifactSlotState> slots
    ) {
        ProjectionHeader header;
        try {
            header = jdbcTemplate.queryForObject("""
                SELECT artifact_set_digest,
                       row_count,
                       component_index_digest,
                       properties_digest,
                       relations_digest,
                       status
                FROM visualization_bim_lw_component_projection_headers
                WHERE artifact_set_id = :artifactSetId
                FOR UPDATE
                """, Map.of("artifactSetId", artifactSet.id()), (resultSet, rowNum) ->
                new ProjectionHeader(
                    resultSet.getString("artifact_set_digest"),
                    resultSet.getLong("row_count"),
                    resultSet.getString("component_index_digest"),
                    resultSet.getString("properties_digest"),
                    resultSet.getString("relations_digest"),
                    resultSet.getString("status")
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException("BIM-LW component projection is missing", exception);
        }
        List<Long> projectionRows = jdbcTemplate.query("""
            SELECT id
            FROM visualization_bim_lw_component_projection_rows
            WHERE artifact_set_id = :artifactSetId
            ORDER BY id
            FOR UPDATE
            """, Map.of("artifactSetId", artifactSet.id()), (row, rowNumber) ->
            row.getLong("id"));
        boolean valid = "COMPLETE".equals(header.status())
            && Objects.equals(header.artifactSetDigest(), artifactSet.artifactSetDigest())
            && Objects.equals(
                header.componentIndexDigest(), slots.get("COMPONENT_INDEX").checksum()
            )
            && Objects.equals(header.propertiesDigest(), slots.get("PROPERTIES").checksum())
            && Objects.equals(header.relationsDigest(), slots.get("RELATIONS").checksum())
            && header.rowCount() == projectionRows.size();
        if (!valid) {
            throw new IllegalStateException("BIM-LW component projection digest or row count differs");
        }
    }

    private ReadyPointerState lockReadyPointer(ArtifactSetState artifactSet) {
        List<ReadyPointerState> pointers = jdbcTemplate.query("""
            SELECT id, current_artifact_set_id, previous_artifact_set_id,
                   pointer_epoch, row_version, current_target_generation
            FROM visualization_bim_lw_ready_pointers
            WHERE project_id = :projectId
              AND model_id = :modelId
              AND revision_id = :revisionId
              AND source_object_version_id = :sourceObjectVersionId
              AND desired_profile = :desiredProfile
              AND readiness_level = 'VISUAL'
            FOR UPDATE
            """, scopeParameters(artifactSet), (row, rowNumber) ->
            new ReadyPointerState(
                row.getLong("id"),
                row.getLong("current_artifact_set_id"),
                nullableLong(row.getObject("previous_artifact_set_id")),
                row.getLong("pointer_epoch"),
                row.getLong("row_version"),
                row.getLong("current_target_generation"),
                0
            ));
        if (pointers.size() > 1) {
            throw new IllegalStateException("BIM-LW READY scope has multiple pointers");
        }
        if (!pointers.isEmpty()) {
            ReadyPointerState pointer = pointers.get(0);
            PointerPublicationIdentity current = readPointerPublicationIdentity(
                pointer.currentArtifactSetId()
            );
            if (pointer.currentTargetGeneration() != current.targetGeneration()) {
                throw new IllegalStateException(
                    "BIM-LW READY pointer target generation is internally inconsistent"
                );
            }
            return new ReadyPointerState(
                pointer.id(),
                pointer.currentArtifactSetId(),
                pointer.previousArtifactSetId(),
                pointer.pointerEpoch(),
                pointer.rowVersion(),
                pointer.currentTargetGeneration(),
                current.attemptNo()
            );
        }
        return pointers.isEmpty() ? null : pointers.get(0);
    }

    private PointerPublicationIdentity readPointerPublicationIdentity(long artifactSetId) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT job.target_generation, attempt.attempt_no
                FROM visualization_bim_lw_artifact_sets artifact
                JOIN visualization_bim_lw_jobs job ON job.id = artifact.job_id
                JOIN visualization_bim_lw_attempts attempt ON attempt.id = artifact.attempt_id
                WHERE artifact.id = :artifactSetId
                FOR SHARE
                """, Map.of("artifactSetId", artifactSetId), (row, rowNumber) ->
                new PointerPublicationIdentity(
                    row.getLong("target_generation"),
                    row.getInt("attempt_no")
                ));
        } catch (EmptyResultDataAccessException error) {
            throw new IllegalStateException("BIM-LW READY pointer target is missing", error);
        }
    }

    private ReadyPointerState insertReadyPointer(
        ArtifactSetState artifactSet,
        PublicationJobState job,
        PublicationAttemptState attempt
    ) {
        var parameters = scopeParameters(artifactSet)
            .addValue("artifactSetId", artifactSet.id());
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_bim_lw_ready_pointers (
                project_id, model_id, file_id, revision_id,
                source_object_version_id, desired_profile, readiness_level,
                current_artifact_set_id, current_target_generation,
                previous_artifact_set_id
            ) VALUES (
                :projectId, :modelId, :fileId, :revisionId,
                :sourceObjectVersionId, :desiredProfile, 'VISUAL',
                :artifactSetId, :targetGeneration, NULL
            )
            """, parameters.addValue(
                "targetGeneration", job.targetGeneration()
            ), keyHolder, new String[] {"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("BIM-LW READY pointer ID was not returned");
        }
        return new ReadyPointerState(
            key.longValue(), artifactSet.id(), null, 1L, 0L,
            job.targetGeneration(), attempt.attemptNo()
        );
    }

    private ReadyPointerState advanceReadyPointer(
        ReadyPointerState pointer,
        ArtifactSetState artifactSet,
        PublicationJobState job,
        PublicationAttemptState attempt
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE visualization_bim_lw_ready_pointers
            SET previous_artifact_set_id = current_artifact_set_id,
                current_artifact_set_id = :artifactSetId,
                current_target_generation = :targetGeneration,
                pointer_epoch = pointer_epoch + 1,
                row_version = row_version + 1,
                published_at = NOW()
            WHERE id = :pointerId AND row_version = :rowVersion
            """, Map.of(
                "artifactSetId", artifactSet.id(),
                "targetGeneration", job.targetGeneration(),
                "pointerId", pointer.id(),
                "rowVersion", pointer.rowVersion()
            ));
        if (updated != 1) {
            throw new IllegalStateException("BIM-LW READY pointer lost its compare-and-set race");
        }
        return new ReadyPointerState(
            pointer.id(),
            artifactSet.id(),
            pointer.currentArtifactSetId(),
            pointer.pointerEpoch() + 1,
            pointer.rowVersion() + 1,
            job.targetGeneration(),
            attempt.attemptNo()
        );
    }

    private void insertOrVerifyOutbox(
        PublishReadyCommand command,
        ArtifactSetState artifactSet,
        List<OutboxBinding> existing
    ) {
        if (!existing.isEmpty()) {
            verifyExactOutboxBinding(existing, command, artifactSet);
            return;
        }
        var parameters = scopeParameters(artifactSet)
            .addValue("eventId", command.eventId())
            .addValue("idempotencyKey", command.idempotencyKey())
            .addValue("artifactSetId", artifactSet.id());
        jdbcTemplate.update("""
            INSERT INTO visualization_bim_lw_outbox (
                event_id, idempotency_key, event_type, artifact_set_id,
                project_id, model_id, file_id, revision_id,
                source_object_version_id, desired_profile, payload_json
            ) VALUES (
                :eventId, :idempotencyKey, 'BIM_VISUAL_READY', :artifactSetId,
                :projectId, :modelId, :fileId, :revisionId,
                :sourceObjectVersionId, :desiredProfile,
                JSON_OBJECT(
                    'artifactSetId', :artifactSetId,
                    'projectId', :projectId,
                    'modelId', :modelId,
                    'revisionId', :revisionId,
                    'sourceObjectVersionId', :sourceObjectVersionId,
                    'profile', :desiredProfile
                )
            )
            ON DUPLICATE KEY UPDATE id = id
            """, parameters);
        verifyExactOutboxBinding(
            lockOutboxBindings(command),
            command,
            artifactSet
        );
    }

    private List<OutboxBinding> lockOutboxBindings(PublishReadyCommand command) {
        List<Long> ids = jdbcTemplate.queryForList("""
            SELECT candidate.id
            FROM (
                SELECT id
                FROM visualization_bim_lw_outbox
                WHERE event_id = :eventId
                UNION
                SELECT id
                FROM visualization_bim_lw_outbox
                WHERE idempotency_key = :idempotencyKey
            ) candidate
            ORDER BY candidate.id
            """, Map.of(
                "eventId", command.eventId(),
                "idempotencyKey", command.idempotencyKey()
            ), Long.class);
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query("""
            SELECT event_id, idempotency_key, event_type, artifact_set_id,
                   project_id, model_id, file_id, revision_id,
                   source_object_version_id, desired_profile, payload_json,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.artifactSetId')) AS UNSIGNED)
                     AS payload_artifact_set_id,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.projectId')) AS UNSIGNED)
                     AS payload_project_id,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.modelId')) AS UNSIGNED)
                     AS payload_model_id,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.revisionId')) AS UNSIGNED)
                     AS payload_revision_id,
                   CAST(JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.sourceObjectVersionId')) AS UNSIGNED)
                     AS payload_source_object_version_id,
                   JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.profile')) AS payload_profile
            FROM visualization_bim_lw_outbox
            WHERE id IN (:outboxIds)
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource().addValue("outboxIds", ids), (resultSet, rowNum) -> new OutboxBinding(
                resultSet.getString("event_id"),
                resultSet.getString("idempotency_key"),
                resultSet.getString("event_type"),
                resultSet.getLong("artifact_set_id"),
                resultSet.getLong("project_id"),
                resultSet.getLong("model_id"),
                resultSet.getLong("file_id"),
                resultSet.getLong("revision_id"),
                resultSet.getLong("source_object_version_id"),
                resultSet.getString("desired_profile"),
                resultSet.getString("payload_json"),
                resultSet.getLong("payload_artifact_set_id"),
                resultSet.getLong("payload_project_id"),
                resultSet.getLong("payload_model_id"),
                resultSet.getLong("payload_revision_id"),
                resultSet.getLong("payload_source_object_version_id"),
                resultSet.getString("payload_profile")
            ));
    }

    private void verifyExactOutboxBinding(
        List<OutboxBinding> bindings,
        PublishReadyCommand command,
        ArtifactSetState artifactSet
    ) {
        boolean exactRetry = bindings.size() == 1
            && Objects.equals(bindings.get(0).eventId(), command.eventId())
            && Objects.equals(bindings.get(0).idempotencyKey(), command.idempotencyKey())
            && "BIM_VISUAL_READY".equals(bindings.get(0).eventType())
            && bindings.get(0).artifactSetId() == artifactSet.id()
            && bindings.get(0).projectId() == artifactSet.projectId()
            && bindings.get(0).modelId() == artifactSet.modelId()
            && bindings.get(0).fileId() == artifactSet.fileId()
            && bindings.get(0).revisionId() == artifactSet.revisionId()
            && bindings.get(0).sourceObjectVersionId()
                == artifactSet.sourceObjectVersionId()
            && Objects.equals(
                bindings.get(0).desiredProfile(), artifactSet.desiredProfile()
            )
            && bindings.get(0).payloadArtifactSetId() == artifactSet.id()
            && bindings.get(0).payloadProjectId() == artifactSet.projectId()
            && bindings.get(0).payloadModelId() == artifactSet.modelId()
            && bindings.get(0).payloadRevisionId() == artifactSet.revisionId()
            && bindings.get(0).payloadSourceObjectVersionId()
                == artifactSet.sourceObjectVersionId()
            && Objects.equals(
                bindings.get(0).payloadProfile(), artifactSet.desiredProfile()
            )
            && exactOutboxPayload(bindings.get(0).payloadJson(), artifactSet);
        if (!exactRetry) {
            throw new IllegalStateException(
                "BIM-LW outbox idempotency key is bound to another publication"
            );
        }
    }

    private boolean exactOutboxPayload(String payloadJson, ArtifactSetState artifactSet) {
        try {
            JsonNode actual = JSON.readTree(payloadJson);
            JsonNode expected = JSON.valueToTree(Map.of(
                "artifactSetId", artifactSet.id(),
                "projectId", artifactSet.projectId(),
                "modelId", artifactSet.modelId(),
                "revisionId", artifactSet.revisionId(),
                "sourceObjectVersionId", artifactSet.sourceObjectVersionId(),
                "profile", artifactSet.desiredProfile()
            ));
            return expected.equals(actual);
        } catch (JsonProcessingException malformed) {
            return false;
        }
    }

    private MapSqlParameterSource scopeParameters(ArtifactSetState state) {
        return new MapSqlParameterSource()
            .addValue("projectId", state.projectId())
            .addValue("modelId", state.modelId())
            .addValue("fileId", state.fileId())
            .addValue("revisionId", state.revisionId())
            .addValue("sourceObjectVersionId", state.sourceObjectVersionId())
            .addValue("desiredProfile", state.desiredProfile());
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    public record CreateJobCommand(
        String jobKey,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String desiredProfile,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType,
        String priorityClass,
        String requestOrigin,
        Long requestedByUserId
    ) {
        public CreateJobCommand(
            String jobKey,
            long projectId,
            long modelId,
            long fileId,
            long revisionId,
            long sourceRevisionObjectId,
            long sourceObjectVersionId,
            String desiredProfile,
            String packageSchemaVersion,
            String desiredWorkerBuildId,
            String desiredConverterVersion,
            String desiredConfigHash,
            String sourceChecksum,
            long sourceSizeBytes,
            String sourceMimeType
        ) {
            this(
                jobKey, projectId, modelId, fileId, revisionId,
                sourceRevisionObjectId, sourceObjectVersionId, desiredProfile,
                packageSchemaVersion, desiredWorkerBuildId,
                desiredConverterVersion, desiredConfigHash, sourceChecksum,
                sourceSizeBytes, sourceMimeType, "LEGACY", "LEGACY", null
            );
        }

        public CreateJobCommand {
            if (!Set.of("MANUAL_HIGH", "AUTO_NORMAL", "LEGACY")
                .contains(priorityClass)) {
                throw new IllegalArgumentException("BIM-LW priority class is invalid");
            }
            if (!Set.of("MANUAL", "AUTO", "LEGACY").contains(requestOrigin)) {
                throw new IllegalArgumentException("BIM-LW request origin is invalid");
            }
            if ("MANUAL".equals(requestOrigin)
                && (requestedByUserId == null || requestedByUserId <= 0L)) {
                throw new IllegalArgumentException("manual BIM-LW job requires an actor");
            }
        }
    }

    private record CanonicalPhysicalSource(
        long storageObjectId,
        String physicalObjectVersionId
    ) {
        private CanonicalPhysicalSource {
            if (storageObjectId <= 0L
                || physicalObjectVersionId == null
                || physicalObjectVersionId.isBlank()) {
                throw new IllegalStateException(
                    "BIM-LW canonical physical source binding is incomplete"
                );
            }
        }
    }

    private record ClaimPolicy(
        long projectId,
        String priorityClass,
        String requestOrigin,
        Long requestedByUserId
    ) { }

    public record StartAttemptCommand(
        long jobId,
        String providerId,
        String workerBuildId,
        String converterVersion,
        String providerVersion,
        String configDigest,
        String fencingToken,
        String leaseOwner,
        int leaseSeconds,
        String authenticatedNodeHandle
    ) {

        public StartAttemptCommand(long jobId, String providerId, String workerBuildId,
            String converterVersion, String providerVersion, String configDigest,
            String fencingToken, String leaseOwner, int leaseSeconds) {
            this(jobId, providerId, workerBuildId, converterVersion, providerVersion,
                configDigest, fencingToken, leaseOwner, leaseSeconds, null);
        }

        @Override
        public String toString() {
            return "StartAttemptCommand[jobId=" + jobId
                + ", providerId=" + providerId
                + ", workerBuildId=" + workerBuildId
                + ", converterVersion=" + converterVersion
                + ", providerVersion=" + providerVersion
                + ", configDigest=" + configDigest
                + ", fencingToken=<redacted>"
                + ", leaseOwner=<redacted>"
                + ", leaseSeconds=" + leaseSeconds + "]";
        }
    }

    public record StartedAttempt(long attemptId, int attemptNo, long leaseEpoch, boolean joinedCallerTransaction) {
        public StartedAttempt(long attemptId, int attemptNo, long leaseEpoch) { this(attemptId, attemptNo, leaseEpoch, false); }
    }

    public record ExactPendingIdentity(
        long jobId, long projectId, long modelId, long fileId, long revisionId,
        long revisionObjectId, long objectVersionId, long storageObjectId,
        String physicalObjectVersionId, String sourceChecksum, long sourceSizeBytes,
        long targetGeneration
    ) {
        public ExactPendingIdentity {
            if (jobId <= 0 || projectId <= 0 || modelId <= 0 || fileId <= 0 || revisionId <= 0
                || revisionObjectId <= 0 || objectVersionId <= 0 || storageObjectId <= 0
                || physicalObjectVersionId == null || physicalObjectVersionId.isBlank()
                || sourceChecksum == null || !sourceChecksum.matches("[0-9a-f]{64}")
                || sourceSizeBytes <= 0 || targetGeneration <= 0) {
                throw new IllegalArgumentException("BIM-LW exact pending identity is incomplete");
            }
        }

        private boolean matches(TargetScope target) {
            return projectId == target.projectId() && modelId == target.modelId()
                && fileId == target.fileId() && revisionId == target.revisionId()
                && revisionObjectId == target.sourceRevisionObjectId()
                && objectVersionId == target.sourceObjectVersionId()
                && "BIM_VIEW".equals(target.desiredProfile());
        }

        private boolean matches(DesiredTargetState target) {
            return matches(target.targetScope()) && jobId == target.jobId()
                && targetGeneration == target.targetGeneration()
                && Objects.equals(storageObjectId, target.sourceStorageObjectId())
                && physicalObjectVersionId.equals(target.sourcePhysicalObjectVersionId())
                && sourceChecksum.equals(target.sourceChecksum()) && sourceSizeBytes == target.sourceSizeBytes()
                && "application/ifc".equals(normalizeMimeType(target.sourceMimeType()))
                && BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION.equals(target.packageSchemaVersion());
        }

        private boolean matches(PublicationJobState target) {
            return matches(target.targetScope()) && jobId == target.id()
                && targetGeneration == target.targetGeneration()
                && Objects.equals(storageObjectId, target.sourceStorageObjectId())
                && physicalObjectVersionId.equals(target.sourcePhysicalObjectVersionId())
                && sourceChecksum.equals(target.sourceChecksum()) && sourceSizeBytes == target.sourceSizeBytes()
                && "application/ifc".equals(normalizeMimeType(target.sourceMimeType()));
        }

        @Override
        public String toString() {
            return "ExactPendingIdentity[scope=<redacted>]";
        }
    }

    private record ExactPendingClaim(ExactPendingIdentity identity, BimLwV2AttemptOwnershipProbe slot) { }
    private record MacPublication(ExactPendingIdentity expected, BimLwV2AttemptClaim claim,
                                  BimLwV2AttemptOwnershipProbe slot) { }

    private enum StartPolicy {
        STARTABLE(Set.of("PENDING", "READY", "RETRYABLE_FAILED")),
        PENDING_ONLY(Set.of("PENDING"));

        private final Set<String> acceptedStatuses;

        StartPolicy(Set<String> acceptedStatuses) {
            this.acceptedStatuses = acceptedStatuses;
        }

        private boolean accepts(String status) {
            return acceptedStatuses.contains(status);
        }
    }

    private record DesiredTargetState(
        long jobId,
        String status,
        long targetGeneration,
        String workerBuildId,
        String converterVersion,
        String configHash,
        String packageSchemaVersion,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType,
        Long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        TargetScope targetScope
    ) {
    }

    private record JobIdentityState(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        Long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String desiredProfile,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType
    ) {
    }

    public record PublishReadyCommand(
        long artifactSetId,
        long expectedAttemptId,
        long leaseEpoch,
        String fencingToken,
        String eventId,
        String idempotencyKey
    ) {
    }

    public record PublicationResult(
        long pointerId,
        long currentArtifactSetId,
        Long previousArtifactSetId,
        long pointerEpoch
    ) {
    }

    private record PublicationIdentity(
        long artifactSetId,
        long jobId,
        long attemptId,
        TargetScope targetScope
    ) {
    }

    private record PublicationJobState(
        long id,
        String status,
        long targetGeneration,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType,
        Long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash,
        TargetScope targetScope
    ) {
    }

    private record CanonicalPublicationTarget(
        String projectStatus,
        String projectAssetStatus,
        int projectDeleted,
        String modelStatus,
        int modelDeleted,
        long modelDeleteToken,
        int modelArchived,
        Long modelPublishedRevisionId,
        int fileDeleted,
        long fileDeleteToken,
        int fileQuarantined,
        String fileProcessStatus,
        String fileSourceState,
        Long fileCurrentRevisionId,
        String revisionStatus,
        String revisionChecksum,
        Long revisionSizeBytes,
        String revisionMimeType,
        int sourceBindingCurrentRead,
        int sourceBindingRetired,
        int sourceVersionActive,
        int sourceVersionDeleted,
        long sourceVersionDeleteToken,
        String sourceVersionStorageState,
        String sourceVersionMigrationStatus,
        String sourceVersionChecksum,
        Long sourceVersionSizeBytes,
        String sourceVersionMimeType,
        long sourceStorageObjectId,
        String sourceObjectProvider,
        String sourceObjectVersion,
        int sourceObjectDeleted,
        long sourceObjectDeleteToken,
        String sourceObjectStorageState,
        String sourceObjectMigrationStatus,
        String sourceObjectChecksum,
        Long sourceObjectSizeBytes,
        String sourceObjectMimeType
    ) {
    }

    private record NewestPublicationTarget(
        long jobId,
        long targetGeneration
    ) {
    }

    private record PublicationAttemptState(
        long id,
        long jobId,
        int attemptNo,
        String status,
        String workerBuildId,
        String converterVersion,
        String configDigest,
        long leaseEpoch,
        String fencingToken,
        int leaseValid
    ) {
    }

    private record PublicationBatchState(
        long attemptId,
        long jobId,
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String batchDigest
    ) {
    }

    private record ArtifactSetState(
        long id,
        long jobId,
        long attemptId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        Long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String desiredProfile,
        String artifactSetDigest,
        String artifactStatus,
        long manifestStorageObjectId,
        String manifestChecksum,
        long manifestSizeBytes,
        String manifestContentType
    ) {
    }

    private record ArtifactSlotState(
        long id,
        String slotCode,
        long storageObjectId,
        String checksum,
        long sizeBytes,
        String contentType,
        String verificationStatus
    ) {
    }

    private record CanonicalSourceEvidence(
        int active,
        int versionDeleted,
        String versionState,
        String versionMigrationStatus,
        String versionChecksum,
        Long versionSize,
        long storageObjectId,
        String physicalObjectVersionId,
        String provider,
        int objectDeleted,
        String objectState,
        String objectMigrationStatus,
        String objectChecksum,
        Long objectSize
    ) {
    }

    private record ArtifactStorageEvidence(
        long id,
        String provider,
        String objectVersion,
        String sourceProvider,
        String sourceUriDigest,
        String sourcePathDigest,
        int deleted,
        String storageState,
        String migrationStatus,
        String checksum,
        String contentType,
        Long sizeBytes
    ) {
    }

    private record ProjectionHeader(
        String artifactSetDigest,
        long rowCount,
        String componentIndexDigest,
        String propertiesDigest,
        String relationsDigest,
        String status
    ) {
    }

    private record ReadyPointerState(
        long id,
        long currentArtifactSetId,
        Long previousArtifactSetId,
        long pointerEpoch,
        long rowVersion,
        long currentTargetGeneration,
        int currentAttemptNo
    ) {
    }

    private record PointerPublicationIdentity(
        long targetGeneration,
        int attemptNo
    ) {
    }

    private record TargetScope(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String desiredProfile
    ) {
    }

    private record ApprovedRollout(
        long cohortId,
        long cohortVersion,
        long cohortRowVersion,
        long projectRowVersion
    ) {}

    private record AdmittedJobTarget(
        long jobId,
        long targetGeneration,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String desiredProfile,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash
    ) {}

    private record ExistingAdmission(
        long admissionId,
        long cohortId,
        long cohortVersion,
        long jobId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String desiredProfile,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash,
        long targetGeneration,
        String status
    ) {
        boolean matches(ApprovedRollout rollout, AdmittedJobTarget target) {
            return cohortId == rollout.cohortId()
                && cohortVersion == rollout.cohortVersion()
                && jobId == target.jobId()
                && projectId == target.projectId()
                && modelId == target.modelId()
                && fileId == target.fileId()
                && revisionId == target.revisionId()
                && sourceRevisionObjectId == target.sourceRevisionObjectId()
                && sourceObjectVersionId == target.sourceObjectVersionId()
                && targetGeneration == target.targetGeneration()
                && Objects.equals(desiredProfile, target.desiredProfile())
                && Objects.equals(packageSchemaVersion, target.packageSchemaVersion())
                && Objects.equals(desiredWorkerBuildId, target.desiredWorkerBuildId())
                && Objects.equals(desiredConverterVersion, target.desiredConverterVersion())
                && Objects.equals(desiredConfigHash, target.desiredConfigHash());
        }
    }

    private record OutboxBinding(
        String eventId,
        String idempotencyKey,
        String eventType,
        long artifactSetId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        String desiredProfile,
        String payloadJson,
        long payloadArtifactSetId,
        long payloadProjectId,
        long payloadModelId,
        long payloadRevisionId,
        long payloadSourceObjectVersionId,
        String payloadProfile
    ) {
    }
}
