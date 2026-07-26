package com.zhuoyu.delivery.visualization.bimlw.persistence;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class BimLwV2PublicationRepository {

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

    public BimLwV2PublicationRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public static Set<String> requiredArtifactSlots() {
        return REQUIRED_ARTIFACT_SLOTS;
    }

    public long createOrFindJob(CreateJobCommand command) {
        validateDesiredTarget(
            command.desiredWorkerBuildId(),
            command.desiredConverterVersion(),
            command.desiredConfigHash()
        );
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
            .addValue("sourceMimeType", command.sourceMimeType());
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_bim_lw_jobs (
                job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version, desired_config_hash,
                source_checksum, source_size_bytes, source_mime_type
            ) VALUES (
                :jobKey, :projectId, :modelId, :fileId, :revisionId,
                :sourceRevisionObjectId, :sourceObjectVersionId,
                :desiredProfile, :packageSchemaVersion,
                :desiredWorkerBuildId, :desiredConverterVersion, :desiredConfigHash,
                :sourceChecksum, :sourceSizeBytes, :sourceMimeType
            )
            ON DUPLICATE KEY UPDATE id = LAST_INSERT_ID(id)
            """, parameters, keyHolder, new String[] {"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("BIM-LW job ID was not returned");
        }
        long jobId = key.longValue();
        verifyJobIdentity(jobId, command);
        return jobId;
    }

    public StartedAttempt startAttempt(StartAttemptCommand command) {
        return transactionTemplate.execute(status -> {
            DesiredTargetState desiredTarget = lockJob(command.jobId());
            verifyDesiredAttemptTarget(desiredTarget, command);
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
            jdbcTemplate.update("""
                UPDATE visualization_bim_lw_jobs
                SET status = 'RUNNING', row_version = row_version + 1
                WHERE id = :jobId
                """, Map.of("jobId", command.jobId()));
            return new StartedAttempt(key.longValue(), attemptNo, 1L);
        });
    }

    public PublicationResult publishVisualReady(PublishReadyCommand command) {
        return transactionTemplate.execute(status -> publishVisualReadyInTransaction(command));
    }

    private PublicationResult publishVisualReadyInTransaction(PublishReadyCommand command) {
        ArtifactSetState artifactSet = lockArtifactSet(command.artifactSetId());
        verifyFence(artifactSet, command);
        verifyCanonicalSource(artifactSet);
        Map<String, ArtifactSlotState> slots = verifyArtifactSlots(artifactSet.id());
        verifyProjection(artifactSet, slots);

        ReadyPointerState pointer = lockReadyPointer(artifactSet);
        if (pointer != null && pointer.currentArtifactSetId() == artifactSet.id()) {
            if (!"READY".equals(artifactSet.artifactStatus())
                || !"SUCCEEDED".equals(artifactSet.attemptStatus())) {
                throw new IllegalStateException("BIM-LW READY pointer is internally inconsistent");
            }
            insertOutbox(command, artifactSet);
            return new PublicationResult(
                pointer.id(),
                pointer.currentArtifactSetId(),
                pointer.previousArtifactSetId(),
                pointer.pointerEpoch()
            );
        }
        if (pointer != null && pointer.currentAttemptNo() >= artifactSet.attemptNo()) {
            throw new IllegalStateException("Late BIM-LW attempt cannot replace current READY");
        }
        if (!"PUBLISHING".equals(artifactSet.attemptStatus())) {
            throw new IllegalStateException("BIM-LW attempt is not publishable");
        }
        if (!Set.of("STAGING", "VALIDATING").contains(artifactSet.artifactStatus())) {
            throw new IllegalStateException("BIM-LW artifact set is not publishable");
        }

        int artifactUpdated = jdbcTemplate.update("""
            UPDATE visualization_bim_lw_artifact_sets
            SET status = 'READY', ready_at = NOW()
            WHERE id = :artifactSetId AND status IN ('STAGING', 'VALIDATING')
            """, Map.of("artifactSetId", artifactSet.id()));
        if (artifactUpdated != 1) {
            throw new IllegalStateException("BIM-LW artifact set publication lost its state race");
        }

        int attemptUpdated = jdbcTemplate.update("""
            UPDATE visualization_bim_lw_attempts
            SET status = 'SUCCEEDED', finished_at = NOW(),
                lease_owner = NULL, lease_expires_at = NULL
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

        jdbcTemplate.update("""
            UPDATE visualization_bim_lw_jobs
            SET status = 'READY', row_version = row_version + 1
            WHERE id = :jobId
            """, Map.of("jobId", artifactSet.jobId()));

        ReadyPointerState advanced = pointer == null
            ? insertReadyPointer(artifactSet)
            : advanceReadyPointer(pointer, artifactSet);
        insertOutbox(command, artifactSet);
        return new PublicationResult(
            advanced.id(),
            advanced.currentArtifactSetId(),
            advanced.previousArtifactSetId(),
            advanced.pointerEpoch()
        );
    }

    private DesiredTargetState lockJob(long jobId) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT id, desired_worker_build_id,
                       desired_converter_version, desired_config_hash
                FROM visualization_bim_lw_jobs
                WHERE id = :jobId
                FOR UPDATE
                """, Map.of("jobId", jobId), (resultSet, rowNumber) -> new DesiredTargetState(
                    resultSet.getLong("id"),
                    resultSet.getString("desired_worker_build_id"),
                    resultSet.getString("desired_converter_version"),
                    resultSet.getString("desired_config_hash")
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException("BIM-LW job does not exist", exception);
        }
    }

    private void verifyJobIdentity(long jobId, CreateJobCommand command) {
        try {
            JobIdentityState persisted = jdbcTemplate.queryForObject("""
                SELECT project_id, model_id, file_id, revision_id,
                       source_revision_object_id, source_object_version_id,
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

    private ArtifactSetState lockArtifactSet(long artifactSetId) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT artifact.id,
                       artifact.job_id,
                       artifact.attempt_id,
                       artifact.project_id,
                       artifact.model_id,
                       artifact.file_id,
                       artifact.revision_id,
                       artifact.source_object_version_id,
                       artifact.desired_profile,
                       artifact.artifact_set_digest,
                       artifact.status AS artifact_status,
                       attempt.attempt_no,
                       attempt.status AS attempt_status,
                       attempt.lease_epoch,
                       attempt.fencing_token,
                       CASE
                           WHEN attempt.lease_expires_at > NOW() THEN 1
                           ELSE 0
                       END AS lease_valid,
                       job.source_checksum,
                       job.source_size_bytes,
                       source_version.active AS source_active,
                       source_version.deleted AS source_version_deleted,
                       source_version.storage_state AS source_version_state,
                       source_version.checksum AS source_version_checksum,
                       source_version.size_bytes AS source_version_size,
                       source_object.deleted AS source_object_deleted,
                       source_object.storage_state AS source_object_state,
                       source_object.checksum AS source_object_checksum,
                       source_object.size_bytes AS source_object_size,
                       manifest.deleted AS manifest_deleted,
                       manifest.storage_state AS manifest_state,
                       manifest.checksum AS manifest_object_checksum,
                       manifest.size_bytes AS manifest_object_size,
                       artifact.manifest_checksum,
                       artifact.manifest_size_bytes
                FROM visualization_bim_lw_artifact_sets artifact
                JOIN visualization_bim_lw_jobs job ON job.id = artifact.job_id
                JOIN visualization_bim_lw_attempts attempt ON attempt.id = artifact.attempt_id
                JOIN data_file_object_versions source_version
                  ON source_version.file_id = artifact.file_id
                 AND source_version.id = artifact.source_object_version_id
                JOIN data_storage_objects source_object
                  ON source_object.id = source_version.storage_object_id
                JOIN data_storage_objects manifest
                  ON manifest.id = artifact.manifest_storage_object_id
                WHERE artifact.id = :artifactSetId
                FOR UPDATE
                """, Map.of("artifactSetId", artifactSetId), (resultSet, rowNum) ->
                new ArtifactSetState(
                    resultSet.getLong("id"),
                    resultSet.getLong("job_id"),
                    resultSet.getLong("attempt_id"),
                    resultSet.getLong("project_id"),
                    resultSet.getLong("model_id"),
                    resultSet.getLong("file_id"),
                    resultSet.getLong("revision_id"),
                    resultSet.getLong("source_object_version_id"),
                    resultSet.getString("desired_profile"),
                    resultSet.getString("artifact_set_digest"),
                    resultSet.getString("artifact_status"),
                    resultSet.getInt("attempt_no"),
                    resultSet.getString("attempt_status"),
                    resultSet.getLong("lease_epoch"),
                    resultSet.getString("fencing_token"),
                    resultSet.getInt("lease_valid"),
                    resultSet.getString("source_checksum"),
                    resultSet.getLong("source_size_bytes"),
                    resultSet.getInt("source_active"),
                    resultSet.getInt("source_version_deleted"),
                    resultSet.getString("source_version_state"),
                    resultSet.getString("source_version_checksum"),
                    nullableLong(resultSet.getObject("source_version_size")),
                    resultSet.getInt("source_object_deleted"),
                    resultSet.getString("source_object_state"),
                    resultSet.getString("source_object_checksum"),
                    nullableLong(resultSet.getObject("source_object_size")),
                    resultSet.getInt("manifest_deleted"),
                    resultSet.getString("manifest_state"),
                    resultSet.getString("manifest_object_checksum"),
                    nullableLong(resultSet.getObject("manifest_object_size")),
                    resultSet.getString("manifest_checksum"),
                    resultSet.getLong("manifest_size_bytes")
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException("BIM-LW artifact set does not exist", exception);
        }
    }

    private void verifyFence(ArtifactSetState state, PublishReadyCommand command) {
        if (state.attemptId() != command.expectedAttemptId()
            || state.leaseEpoch() != command.leaseEpoch()
            || !Objects.equals(state.fencingToken(), command.fencingToken())) {
            throw new IllegalStateException("BIM-LW publication fence does not match");
        }
        if (!"SUCCEEDED".equals(state.attemptStatus()) && state.leaseValid() != 1) {
            throw new IllegalStateException("BIM-LW publication lease expired");
        }
    }

    private void verifyCanonicalSource(ArtifactSetState state) {
        boolean sourceValid = state.sourceActive() == 1
            && state.sourceVersionDeleted() == 0
            && state.sourceObjectDeleted() == 0
            && "OBJECT_STORED".equals(state.sourceVersionState())
            && "OBJECT_STORED".equals(state.sourceObjectState())
            && Objects.equals(state.sourceChecksum(), state.sourceVersionChecksum())
            && Objects.equals(state.sourceChecksum(), state.sourceObjectChecksum())
            && state.sourceVersionSize() != null
            && state.sourceObjectSize() != null
            && state.sourceSizeBytes() == state.sourceVersionSize()
            && state.sourceSizeBytes() == state.sourceObjectSize();
        if (!sourceValid) {
            throw new IllegalStateException("BIM-LW canonical source is not an exact readable object");
        }
        boolean manifestValid = state.manifestDeleted() == 0
            && "OBJECT_STORED".equals(state.manifestState())
            && Objects.equals(state.manifestChecksum(), state.manifestObjectChecksum())
            && state.manifestObjectSize() != null
            && state.manifestSizeBytes() == state.manifestObjectSize();
        if (!manifestValid) {
            throw new IllegalStateException("BIM-LW manifest object is not exact and readable");
        }
    }

    private Map<String, ArtifactSlotState> verifyArtifactSlots(long artifactSetId) {
        List<ArtifactSlotState> rows = jdbcTemplate.query("""
            SELECT slot.slot_code,
                   slot.checksum,
                   slot.size_bytes,
                   slot.verification_status,
                   object.deleted AS object_deleted,
                   object.storage_state AS object_state,
                   object.checksum AS object_checksum,
                   object.size_bytes AS object_size
            FROM visualization_bim_lw_artifact_slots slot
            JOIN data_storage_objects object ON object.id = slot.storage_object_id
            WHERE slot.artifact_set_id = :artifactSetId
            """, Map.of("artifactSetId", artifactSetId), (resultSet, rowNum) ->
            new ArtifactSlotState(
                resultSet.getString("slot_code"),
                resultSet.getString("checksum"),
                resultSet.getLong("size_bytes"),
                resultSet.getString("verification_status"),
                resultSet.getInt("object_deleted"),
                resultSet.getString("object_state"),
                resultSet.getString("object_checksum"),
                nullableLong(resultSet.getObject("object_size"))
            ));
        Map<String, ArtifactSlotState> slots = rows.stream().collect(
            java.util.stream.Collectors.toUnmodifiableMap(ArtifactSlotState::slotCode, row -> row)
        );
        if (!slots.keySet().equals(REQUIRED_ARTIFACT_SLOTS)) {
            throw new IllegalStateException("BIM-LW artifact set must contain exactly eight slots");
        }
        boolean invalid = slots.values().stream().anyMatch(slot ->
            !"VERIFIED".equals(slot.verificationStatus())
                || slot.objectDeleted() != 0
                || !"OBJECT_STORED".equals(slot.objectState())
                || !Objects.equals(slot.checksum(), slot.objectChecksum())
                || slot.objectSize() == null
                || slot.sizeBytes() != slot.objectSize()
        );
        if (invalid) {
            throw new IllegalStateException("BIM-LW artifact slot is not exact and readable");
        }
        return slots;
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
        Long actualRows = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM visualization_bim_lw_component_projection_rows
            WHERE artifact_set_id = :artifactSetId
            """, Map.of("artifactSetId", artifactSet.id()), Long.class);
        boolean valid = "COMPLETE".equals(header.status())
            && Objects.equals(header.artifactSetDigest(), artifactSet.artifactSetDigest())
            && Objects.equals(
                header.componentIndexDigest(), slots.get("COMPONENT_INDEX").checksum()
            )
            && Objects.equals(header.propertiesDigest(), slots.get("PROPERTIES").checksum())
            && Objects.equals(header.relationsDigest(), slots.get("RELATIONS").checksum())
            && actualRows != null
            && header.rowCount() == actualRows;
        if (!valid) {
            throw new IllegalStateException("BIM-LW component projection digest or row count differs");
        }
    }

    private ReadyPointerState lockReadyPointer(ArtifactSetState artifactSet) {
        List<ReadyPointerState> pointers = jdbcTemplate.query("""
            SELECT pointer.id,
                   pointer.current_artifact_set_id,
                   pointer.previous_artifact_set_id,
                   pointer.pointer_epoch,
                   pointer.row_version,
                   current_attempt.attempt_no AS current_attempt_no
            FROM visualization_bim_lw_ready_pointers pointer
            JOIN visualization_bim_lw_artifact_sets current_set
              ON current_set.id = pointer.current_artifact_set_id
            JOIN visualization_bim_lw_attempts current_attempt
              ON current_attempt.id = current_set.attempt_id
            WHERE pointer.project_id = :projectId
              AND pointer.model_id = :modelId
              AND pointer.revision_id = :revisionId
              AND pointer.source_object_version_id = :sourceObjectVersionId
              AND pointer.desired_profile = :desiredProfile
              AND pointer.readiness_level = 'VISUAL'
            FOR UPDATE
            """, scopeParameters(artifactSet), (resultSet, rowNum) ->
            new ReadyPointerState(
                resultSet.getLong("id"),
                resultSet.getLong("current_artifact_set_id"),
                nullableLong(resultSet.getObject("previous_artifact_set_id")),
                resultSet.getLong("pointer_epoch"),
                resultSet.getLong("row_version"),
                resultSet.getInt("current_attempt_no")
            ));
        return pointers.isEmpty() ? null : pointers.getFirst();
    }

    private ReadyPointerState insertReadyPointer(ArtifactSetState artifactSet) {
        var parameters = scopeParameters(artifactSet)
            .addValue("artifactSetId", artifactSet.id());
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO visualization_bim_lw_ready_pointers (
                project_id, model_id, file_id, revision_id,
                source_object_version_id, desired_profile, readiness_level,
                current_artifact_set_id, previous_artifact_set_id
            ) VALUES (
                :projectId, :modelId, :fileId, :revisionId,
                :sourceObjectVersionId, :desiredProfile, 'VISUAL',
                :artifactSetId, NULL
            )
            """, parameters, keyHolder, new String[] {"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("BIM-LW READY pointer ID was not returned");
        }
        return new ReadyPointerState(key.longValue(), artifactSet.id(), null, 1L, 0L,
            artifactSet.attemptNo());
    }

    private ReadyPointerState advanceReadyPointer(
        ReadyPointerState pointer,
        ArtifactSetState artifactSet
    ) {
        int updated = jdbcTemplate.update("""
            UPDATE visualization_bim_lw_ready_pointers
            SET previous_artifact_set_id = current_artifact_set_id,
                current_artifact_set_id = :artifactSetId,
                pointer_epoch = pointer_epoch + 1,
                row_version = row_version + 1,
                published_at = NOW()
            WHERE id = :pointerId AND row_version = :rowVersion
            """, Map.of(
                "artifactSetId", artifactSet.id(),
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
            artifactSet.attemptNo()
        );
    }

    private void insertOutbox(PublishReadyCommand command, ArtifactSetState artifactSet) {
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
        verifyOutboxBinding(command, artifactSet);
    }

    private void verifyOutboxBinding(
        PublishReadyCommand command,
        ArtifactSetState artifactSet
    ) {
        List<OutboxBinding> bindings = jdbcTemplate.query("""
            SELECT event_id, idempotency_key, event_type, artifact_set_id,
                   project_id, model_id, file_id, revision_id,
                   source_object_version_id, desired_profile
            FROM visualization_bim_lw_outbox
            WHERE event_id = :eventId OR idempotency_key = :idempotencyKey
            FOR UPDATE
            """, Map.of(
                "eventId", command.eventId(),
                "idempotencyKey", command.idempotencyKey()
            ), (resultSet, rowNum) -> new OutboxBinding(
                resultSet.getString("event_id"),
                resultSet.getString("idempotency_key"),
                resultSet.getString("event_type"),
                resultSet.getLong("artifact_set_id"),
                resultSet.getLong("project_id"),
                resultSet.getLong("model_id"),
                resultSet.getLong("file_id"),
                resultSet.getLong("revision_id"),
                resultSet.getLong("source_object_version_id"),
                resultSet.getString("desired_profile")
            ));
        boolean exactRetry = bindings.size() == 1
            && Objects.equals(bindings.getFirst().idempotencyKey(), command.idempotencyKey())
            && "BIM_VISUAL_READY".equals(bindings.getFirst().eventType())
            && bindings.getFirst().artifactSetId() == artifactSet.id()
            && bindings.getFirst().projectId() == artifactSet.projectId()
            && bindings.getFirst().modelId() == artifactSet.modelId()
            && bindings.getFirst().fileId() == artifactSet.fileId()
            && bindings.getFirst().revisionId() == artifactSet.revisionId()
            && bindings.getFirst().sourceObjectVersionId()
                == artifactSet.sourceObjectVersionId()
            && Objects.equals(
                bindings.getFirst().desiredProfile(), artifactSet.desiredProfile()
            );
        if (!exactRetry) {
            throw new IllegalStateException(
                "BIM-LW outbox idempotency key is bound to another publication"
            );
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
        String sourceMimeType
    ) {
    }

    public record StartAttemptCommand(
        long jobId,
        String providerId,
        String workerBuildId,
        String converterVersion,
        String providerVersion,
        String configDigest,
        String fencingToken,
        String leaseOwner,
        int leaseSeconds
    ) {
    }

    public record StartedAttempt(long attemptId, int attemptNo, long leaseEpoch) {
    }

    private record DesiredTargetState(
        long jobId,
        String workerBuildId,
        String converterVersion,
        String configHash
    ) {
    }

    private record JobIdentityState(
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

    private record ArtifactSetState(
        long id,
        long jobId,
        long attemptId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        String desiredProfile,
        String artifactSetDigest,
        String artifactStatus,
        int attemptNo,
        String attemptStatus,
        long leaseEpoch,
        String fencingToken,
        int leaseValid,
        String sourceChecksum,
        long sourceSizeBytes,
        int sourceActive,
        int sourceVersionDeleted,
        String sourceVersionState,
        String sourceVersionChecksum,
        Long sourceVersionSize,
        int sourceObjectDeleted,
        String sourceObjectState,
        String sourceObjectChecksum,
        Long sourceObjectSize,
        int manifestDeleted,
        String manifestState,
        String manifestObjectChecksum,
        Long manifestObjectSize,
        String manifestChecksum,
        long manifestSizeBytes
    ) {
    }

    private record ArtifactSlotState(
        String slotCode,
        String checksum,
        long sizeBytes,
        String verificationStatus,
        int objectDeleted,
        String objectState,
        String objectChecksum,
        Long objectSize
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
        int currentAttemptNo
    ) {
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
        String desiredProfile
    ) {
    }
}
