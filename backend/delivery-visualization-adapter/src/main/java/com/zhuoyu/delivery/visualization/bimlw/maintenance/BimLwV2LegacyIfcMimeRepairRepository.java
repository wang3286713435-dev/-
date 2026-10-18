package com.zhuoyu.delivery.visualization.bimlw.maintenance;

import java.util.List;
import java.util.Map;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BimLwV2LegacyIfcMimeRepairRepository {

    private static final String LEGACY = BimLwV2LegacyIfcMimeRepairPolicy.LEGACY_MIME;
    private static final String IFC = BimLwV2LegacyIfcMimeRepairPolicy.IFC_MIME;

    private final NamedParameterJdbcTemplate jdbc;

    public BimLwV2LegacyIfcMimeRepairRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public RepairResult repair(RepairCommand command) {
        MapSqlParameterSource parameters = command.parameters();
        LockedSource source = lockSource(parameters);
        Counts counts = counts(parameters, source.storageObjectId());
        BimLwV2LegacyIfcMimeRepairPolicy.Decision decision =
            BimLwV2LegacyIfcMimeRepairPolicy.decide(source.snapshot(command, counts));
        if (decision == BimLwV2LegacyIfcMimeRepairPolicy.Decision.ALREADY_REPAIRED) {
            return new RepairResult(command.jobId(), false, IFC);
        }

        requireOne(updateJob(parameters), "job");
        requireOne(updateFile(parameters), "file");
        requireOne(updateRevision(parameters), "revision");
        requireOne(updateObjectVersion(parameters), "object version");
        requireOne(updateStorageObject(parameters, source.storageObjectId()), "storage object");
        return new RepairResult(command.jobId(), true, IFC);
    }

    private LockedSource lockSource(MapSqlParameterSource parameters) {
        try {
            return jdbc.queryForObject("""
                SELECT job.project_id, job.model_id, job.file_id, job.revision_id,
                       job.source_revision_object_id, job.source_object_version_id,
                       job.status AS job_status,
                       job.source_checksum AS job_checksum,
                       job.source_size_bytes AS job_size,
                       job.source_mime_type AS job_mime,
                       file.file_kind, file.original_name, file.mime_type AS file_mime,
                       revision.checksum AS revision_checksum,
                       revision.size_bytes AS revision_size,
                       revision.mime_type AS revision_mime,
                       source_version.checksum AS object_version_checksum,
                       source_version.size_bytes AS object_version_size,
                       source_version.content_type AS object_version_mime,
                       source_object.id AS storage_object_id,
                       source_object.checksum AS storage_object_checksum,
                       source_object.size_bytes AS storage_object_size,
                       source_object.content_type AS storage_object_mime,
                       CASE WHEN project.status = 'ACTIVE'
                                  AND project.asset_status = 'ACTIVE'
                                  AND project.deleted = 0
                                  AND model.status = 'PUBLISHED'
                                  AND model.deleted = 0
                                  AND model.delete_token = 0
                                  AND model.archived_at IS NULL
                                  AND model.published_revision_id = job.revision_id
                                  AND file.deleted = 0
                                  AND file.delete_token = 0
                                  AND file.logical_quarantine_record_id IS NULL
                                  AND file.source_state = 'SOURCE_ACTIVE'
                                  AND file.current_revision_id = job.revision_id
                                  AND revision.status = 'READY'
                                  AND binding.current_read = 1
                                  AND binding.retired_at IS NULL
                                  AND source_version.active = 1
                                  AND source_version.deleted = 0
                                  AND source_version.delete_token = 0
                                  AND source_version.storage_state = 'OBJECT_STORED'
                                  AND source_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
                                  AND source_object.provider = 'MINIO'
                                  AND source_object.deleted = 0
                                  AND source_object.delete_token = 0
                                  AND source_object.storage_state = 'OBJECT_STORED'
                                  AND source_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
                            THEN 1 ELSE 0 END AS canonical_active
                FROM visualization_bim_lw_jobs job
                JOIN core_projects project ON project.id = job.project_id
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
                JOIN data_file_revision_objects binding
                  ON binding.project_id = job.project_id
                 AND binding.file_id = job.file_id
                 AND binding.revision_id = job.revision_id
                 AND binding.object_version_id = job.source_object_version_id
                 AND binding.id = job.source_revision_object_id
                JOIN data_file_object_versions source_version
                  ON source_version.file_id = job.file_id
                 AND source_version.id = job.source_object_version_id
                JOIN data_storage_objects source_object
                  ON source_object.id = source_version.storage_object_id
                 AND source_object.id = job.source_storage_object_id
                 AND source_object.exact_source_pin = job.source_physical_object_version_id
                WHERE job.id = :jobId
                FOR UPDATE
                """, parameters, (row, rowNumber) -> new LockedSource(
                    row.getLong("project_id"), row.getLong("model_id"),
                    row.getLong("file_id"), row.getLong("revision_id"),
                    row.getLong("source_revision_object_id"),
                    row.getLong("source_object_version_id"),
                    row.getString("job_status"), row.getString("file_kind"),
                    row.getString("original_name"), row.getString("job_checksum"),
                    row.getLong("job_size"), row.getString("revision_checksum"),
                    row.getLong("revision_size"), row.getString("object_version_checksum"),
                    row.getLong("object_version_size"), row.getString("storage_object_checksum"),
                    row.getLong("storage_object_size"), row.getString("job_mime"),
                    row.getString("file_mime"), row.getString("revision_mime"),
                    row.getString("object_version_mime"), row.getString("storage_object_mime"),
                    row.getLong("storage_object_id"), row.getInt("canonical_active") == 1
                ));
        } catch (EmptyResultDataAccessException exception) {
            throw new IllegalStateException(
                "BIM-LW legacy IFC MIME repair rejected: exact source does not exist",
                exception
            );
        }
    }

    private Counts counts(MapSqlParameterSource parameters, long storageObjectId) {
        parameters.addValue("storageObjectId", storageObjectId);
        return jdbc.queryForObject("""
            SELECT
              (SELECT COUNT(*) FROM visualization_bim_lw_attempts
                 WHERE job_id = :jobId) AS attempts,
              (SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets
                 WHERE job_id = :jobId) AS artifacts,
              (SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers
                 WHERE project_id = :projectId AND model_id = :modelId
                   AND file_id = :fileId AND revision_id = :revisionId
                   AND source_object_version_id = :objectVersionId) AS ready_count,
              (SELECT COUNT(*) FROM visualization_bim_lw_rollout_admissions
                 WHERE job_id = :jobId) AS admissions,
              (SELECT COUNT(*) FROM data_file_object_versions
                 WHERE storage_object_id = :storageObjectId) AS physical_references
            """, parameters, (row, rowNumber) -> new Counts(
                row.getInt("attempts"), row.getInt("artifacts"),
                row.getInt("ready_count"), row.getInt("admissions"),
                row.getInt("physical_references")
            ));
    }

    private int updateJob(MapSqlParameterSource parameters) {
        return jdbc.update("""
            UPDATE visualization_bim_lw_jobs
            SET source_mime_type = :ifcMime,
                row_version = row_version + 1
            WHERE id = :jobId AND status = 'PENDING'
              AND source_mime_type = :legacyMime
              AND project_id = :projectId AND model_id = :modelId
              AND file_id = :fileId AND revision_id = :revisionId
              AND source_revision_object_id = :revisionObjectId
              AND source_object_version_id = :objectVersionId
            """, withMimes(parameters));
    }

    private int updateFile(MapSqlParameterSource parameters) {
        return jdbc.update("""
            UPDATE data_file_resources
            SET mime_type = :ifcMime, row_version = row_version + 1
            WHERE project_id = :projectId AND id = :fileId
              AND file_kind = 'MODEL' AND LOWER(original_name) LIKE '%.ifc'
              AND current_revision_id = :revisionId
              AND mime_type = :legacyMime
            """, withMimes(parameters));
    }

    private int updateRevision(MapSqlParameterSource parameters) {
        return jdbc.update("""
            UPDATE data_file_revisions
            SET mime_type = :ifcMime
            WHERE project_id = :projectId AND file_id = :fileId
              AND id = :revisionId AND mime_type = :legacyMime
            """, withMimes(parameters));
    }

    private int updateObjectVersion(MapSqlParameterSource parameters) {
        return jdbc.update("""
            UPDATE data_file_object_versions
            SET content_type = :ifcMime
            WHERE file_id = :fileId AND id = :objectVersionId
              AND active = 1 AND content_type = :legacyMime
            """, withMimes(parameters));
    }

    private int updateStorageObject(MapSqlParameterSource parameters, long storageObjectId) {
        parameters.addValue("storageObjectId", storageObjectId);
        return jdbc.update("""
            UPDATE data_storage_objects
            SET content_type = :ifcMime
            WHERE id = :storageObjectId AND provider = 'MINIO'
              AND content_type = :legacyMime
            """, withMimes(parameters));
    }

    private static MapSqlParameterSource withMimes(MapSqlParameterSource parameters) {
        return parameters.addValue("legacyMime", LEGACY).addValue("ifcMime", IFC);
    }

    private static void requireOne(int count, String target) {
        if (count != 1) {
            throw new IllegalStateException(
                "BIM-LW legacy IFC MIME repair lost the locked " + target
            );
        }
    }

    public record RepairCommand(
        long jobId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId
    ) {
        public RepairCommand {
            if (jobId <= 0 || projectId <= 0 || modelId <= 0 || fileId <= 0
                || revisionId <= 0 || revisionObjectId <= 0 || objectVersionId <= 0) {
                throw new IllegalArgumentException("BIM-LW repair identities must be positive");
            }
        }

        MapSqlParameterSource parameters() {
            return new MapSqlParameterSource()
                .addValue("jobId", jobId).addValue("projectId", projectId)
                .addValue("modelId", modelId).addValue("fileId", fileId)
                .addValue("revisionId", revisionId)
                .addValue("revisionObjectId", revisionObjectId)
                .addValue("objectVersionId", objectVersionId);
        }
    }

    public record RepairResult(long jobId, boolean changed, String sourceMimeType) {
    }

    private record Counts(
        int attempts,
        int artifacts,
        int ready,
        int admissions,
        int physicalReferences
    ) {
    }

    private record LockedSource(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String jobStatus,
        String fileKind,
        String fileName,
        String jobChecksum,
        long jobSize,
        String revisionChecksum,
        long revisionSize,
        String objectVersionChecksum,
        long objectVersionSize,
        String storageObjectChecksum,
        long storageObjectSize,
        String jobMime,
        String fileMime,
        String revisionMime,
        String objectVersionMime,
        String storageObjectMime,
        long storageObjectId,
        boolean canonicalActive
    ) {
        BimLwV2LegacyIfcMimeRepairPolicy.Snapshot snapshot(
            RepairCommand command,
            Counts counts
        ) {
            if (!canonicalActive) {
                throw new IllegalStateException(
                    "BIM-LW legacy IFC MIME repair rejected: canonical lifecycle drifted"
                );
            }
            return new BimLwV2LegacyIfcMimeRepairPolicy.Snapshot(
                command.jobId(), command.projectId(), command.modelId(), command.fileId(),
                command.revisionId(), command.revisionObjectId(), command.objectVersionId(),
                projectId, modelId, fileId, revisionId, revisionObjectId, objectVersionId,
                jobStatus, fileKind, fileName, jobChecksum, jobSize,
                revisionChecksum, revisionSize, objectVersionChecksum, objectVersionSize,
                storageObjectChecksum, storageObjectSize, jobMime, fileMime,
                revisionMime, objectVersionMime, storageObjectMime,
                counts.attempts(), counts.artifacts(), counts.ready(), counts.admissions(),
                counts.physicalReferences()
            );
        }
    }
}
