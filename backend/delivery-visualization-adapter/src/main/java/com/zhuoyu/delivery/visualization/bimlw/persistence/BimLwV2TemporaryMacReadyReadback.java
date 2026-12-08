package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryMacAuthority.CommittedReady;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryMacAuthority.JobPin;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Independent current-version readback after the standard publisher commits. Not a write authority. */
final class BimLwV2TemporaryMacReadyReadback {
    private final NamedParameterJdbcTemplate jdbc;

    BimLwV2TemporaryMacReadyReadback(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
    }

    Optional<CommittedReady> read(JobPin expected, long pointerId, String cleanupNode) {
        return read(expected, pointerId, cleanupNode, false);
    }

    Optional<CommittedReady> read(JobPin expected, long pointerId, String cleanupNode, boolean pool) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Temporary Mac READY readback requires an independent committed read");
        }
        var source = expected.source().source();
        var params = new MapSqlParameterSource("pointerId", pointerId)
            .addValue("jobId", expected.jobId()).addValue("modelId", expected.modelId())
            .addValue("requester", expected.requester()).addValue("generation", expected.targetGeneration())
            .addValue("projectId", source.projectId()).addValue("fileId", source.fileId())
            .addValue("revisionId", source.revisionId()).addValue("bindingId", source.revisionObjectId())
            .addValue("versionId", source.objectVersionId()).addValue("storageId", expected.source().storageObjectId())
            .addValue("physicalVersion", expected.source().physicalVersion()).addValue("checksum", source.checksum())
            .addValue("bytes", source.sizeBytes()).addValue("cohortKey", expected.cohortKey())
            .addValue("build", expected.runtime().workerBuildId()).addValue("converter", expected.runtime().converterVersion())
            .addValue("config", expected.runtime().configDigest()).addValue("routeEpoch", expected.routeEpoch())
            .addValue("cleanupNode", cleanupNode).addValue("pool", pool);
        var rows = jdbc.query("""
            SELECT pointer.id, pointer.pointer_epoch, asset.id AS asset_id,
                   attempt.id AS attempt_id, attempt.lease_epoch, SHA2(attempt.fencing_token,256) AS fence_digest
            FROM visualization_bim_lw_ready_pointers pointer
            JOIN visualization_bim_lw_artifact_sets asset ON asset.id=pointer.current_artifact_set_id
            JOIN visualization_bim_lw_jobs job ON job.id=asset.job_id
            JOIN visualization_bim_lw_attempts attempt ON attempt.id=asset.attempt_id AND attempt.job_id=job.id
              AND attempt.worker_build_id=job.desired_worker_build_id AND attempt.converter_version=job.desired_converter_version
              AND attempt.config_digest=job.desired_config_hash
            JOIN visualization_bim_lw_local_attempt_cleanup cleanup ON cleanup.job_id=job.id AND cleanup.attempt_id=attempt.id
              AND cleanup.attempt_lease_epoch=attempt.lease_epoch AND cleanup.cleanup_node_id_hash=:cleanupNode
            JOIN visualization_bim_lw_rollout_admissions admission ON admission.job_id=job.id
              AND admission.project_id=job.project_id AND admission.target_generation=job.target_generation
              AND admission.file_id=job.file_id AND admission.model_id=job.model_id AND admission.revision_id=job.revision_id
              AND admission.source_revision_object_id=job.source_revision_object_id
              AND admission.source_object_version_id=job.source_object_version_id
            JOIN visualization_bim_lw_rollout_cohorts cohort ON cohort.id=admission.cohort_id
              AND cohort.cohort_version=admission.cohort_version AND cohort.cohort_key=:cohortKey AND cohort.cohort_version=:routeEpoch
            JOIN core_projects project ON project.id=job.project_id
              AND (project.asset_source='TEMPORARY' OR (:pool AND
                  (project.asset_source='NAS_INITIALIZATION' OR cohort.stage='GENERAL')))
              AND project.status='ACTIVE' AND project.asset_status='ACTIVE' AND project.deleted=0
            JOIN data_model_integrations model ON model.id=job.model_id AND model.project_id=job.project_id
              AND model.model_file_id=job.file_id AND model.published_revision_id=job.revision_id
              AND model.status='PUBLISHED' AND model.deleted=0 AND model.delete_token=0 AND model.archived_at IS NULL
            JOIN data_file_resources file ON file.id=job.file_id AND file.project_id=job.project_id
              AND file.current_revision_id=job.revision_id AND file.deleted=0 AND file.delete_token=0
              AND file.logical_quarantine_record_id IS NULL AND file.source_state='SOURCE_ACTIVE'
              AND UPPER(COALESCE(file.process_status,'ACTIVE')) NOT IN ('ARCHIVED','QUARANTINED','DELETED','DELETE_REQUESTED','PENDING_DELETE')
            JOIN data_file_revisions revision ON revision.id=file.current_revision_id AND revision.file_id=file.id
              AND revision.project_id=file.project_id AND revision.status='READY'
            JOIN data_file_revision_objects binding ON binding.id=job.source_revision_object_id AND binding.revision_id=revision.id
              AND binding.project_id=job.project_id AND binding.file_id=file.id
              AND binding.object_version_id=job.source_object_version_id AND binding.current_read=1 AND binding.retired_at IS NULL
            JOIN data_file_object_versions version ON version.id=binding.object_version_id AND version.file_id=file.id
              AND version.active=1 AND version.deleted=0 AND version.delete_token=0 AND version.storage_state='OBJECT_STORED'
              AND version.migration_status IN ('COMPLETED','NOT_REQUIRED')
            JOIN data_storage_objects source ON source.id=version.storage_object_id AND source.id=:storageId
              AND BINARY source.exact_source_pin=BINARY :physicalVersion AND source.provider='MINIO'
              AND source.deleted=0 AND source.delete_token=0 AND source.storage_state='OBJECT_STORED'
              AND source.migration_status IN ('COMPLETED','NOT_REQUIRED')
            WHERE pointer.id=:pointerId AND pointer.readiness_level='VISUAL' AND pointer.desired_profile='BIM_VIEW'
              AND pointer.project_id=job.project_id AND pointer.model_id=job.model_id AND pointer.revision_id=job.revision_id
              AND pointer.source_object_version_id=job.source_object_version_id AND pointer.current_target_generation=job.target_generation
              AND job.id=:jobId AND job.project_id=:projectId AND job.model_id=:modelId AND job.file_id=:fileId
              AND job.revision_id=:revisionId AND job.source_revision_object_id=:bindingId AND job.source_object_version_id=:versionId
              AND job.source_storage_object_id=:storageId AND BINARY job.source_physical_object_version_id=BINARY :physicalVersion
              AND job.source_checksum=:checksum AND job.source_size_bytes=:bytes
              AND job.target_generation=:generation AND job.requested_by_user_id=:requester
              AND job.priority_class='MANUAL_HIGH' AND job.request_origin='MANUAL'
              AND job.desired_worker_build_id=:build AND job.desired_converter_version=:converter AND job.desired_config_hash=:config
              AND job.status='READY' AND asset.status='READY' AND attempt.status='SUCCEEDED'
              AND asset.source_storage_object_id=source.id AND BINARY asset.source_physical_object_version_id=BINARY :physicalVersion
              AND NOT EXISTS (SELECT 1 FROM visualization_bim_worker_attempt_bindings rb WHERE rb.attempt_id=attempt.id)
              AND revision.size_bytes=:bytes AND version.size_bytes=:bytes AND source.size_bytes=:bytes
              AND LOWER(TRIM(revision.checksum))=:checksum AND LOWER(TRIM(version.checksum))=:checksum
              AND LOWER(TRIM(source.checksum))=:checksum
            LIMIT 2
            """, params, (row, ignored) -> new CommittedReady(expected, row.getLong("attempt_id"), row.getLong("lease_epoch"),
                row.getString("fence_digest"), row.getLong("id"), row.getLong("pointer_epoch"), row.getLong("asset_id")));
        return rows.size() == 1 ? Optional.of(rows.get(0)) : Optional.empty();
    }
}
