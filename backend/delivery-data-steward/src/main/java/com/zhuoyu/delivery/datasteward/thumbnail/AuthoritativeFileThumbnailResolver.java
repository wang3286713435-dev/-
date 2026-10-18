package com.zhuoyu.delivery.datasteward.thumbnail;

import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class AuthoritativeFileThumbnailResolver {

    private static final String BIM_CURRENT_THUMBNAIL = """
        SELECT pointer.project_id,
               pointer.file_id,
               pointer.revision_id,
               pointer.source_object_version_id,
               slot.storage_object_id AS thumbnail_storage_object_id,
               artifact.id AS source_reference_id,
               slot.content_type,
               slot.checksum,
               slot.size_bytes,
               artifact.updated_at
        FROM visualization_bim_lw_ready_pointers pointer
        JOIN visualization_bim_lw_artifact_sets artifact
          ON artifact.id = pointer.current_artifact_set_id
         AND artifact.project_id = pointer.project_id
         AND artifact.model_id = pointer.model_id
         AND artifact.file_id = pointer.file_id
         AND artifact.revision_id = pointer.revision_id
         AND artifact.source_object_version_id = pointer.source_object_version_id
         AND artifact.desired_profile = pointer.desired_profile
         AND artifact.status = 'READY'
         AND artifact.ready_at IS NOT NULL
        JOIN visualization_bim_lw_jobs job
          ON job.id = artifact.job_id
         AND job.project_id = pointer.project_id
         AND job.model_id = pointer.model_id
         AND job.file_id = pointer.file_id
         AND job.revision_id = pointer.revision_id
         AND job.source_object_version_id = pointer.source_object_version_id
         AND job.desired_profile = pointer.desired_profile
         AND job.target_generation = pointer.current_target_generation
         AND job.status = 'READY'
        JOIN data_model_integrations model
          ON model.project_id = pointer.project_id
         AND model.id = pointer.model_id
         AND model.model_file_id = pointer.file_id
         AND model.published_revision_id = pointer.revision_id
         AND model.deleted = 0
         AND model.delete_token = 0
         AND model.archived_at IS NULL
        JOIN data_file_resources file
          ON file.project_id = pointer.project_id
         AND file.id = pointer.file_id
         AND file.current_revision_id = pointer.revision_id
         AND file.deleted = 0
         AND file.delete_token = 0
         AND file.logical_quarantine_record_id IS NULL
         AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
             'ARCHIVED', 'QUARANTINED', 'DELETED',
             'DELETE_REQUESTED', 'PENDING_DELETE'
         )
        JOIN data_file_revisions revision
          ON revision.project_id = pointer.project_id
         AND revision.file_id = pointer.file_id
         AND revision.id = pointer.revision_id
         AND revision.status = 'READY'
        JOIN data_file_revision_objects binding
          ON binding.project_id = pointer.project_id
         AND binding.file_id = pointer.file_id
         AND binding.revision_id = pointer.revision_id
         AND binding.object_version_id = pointer.source_object_version_id
         AND binding.current_read = 1
         AND binding.retired_at IS NULL
        JOIN data_file_object_versions source_version
          ON source_version.file_id = pointer.file_id
         AND source_version.id = pointer.source_object_version_id
         AND source_version.active = 1
         AND source_version.deleted = 0
         AND source_version.delete_token = 0
         AND source_version.storage_state = 'OBJECT_STORED'
         AND LOWER(source_version.checksum) = LOWER(revision.checksum)
         AND source_version.size_bytes = revision.size_bytes
         AND source_version.checksum = job.source_checksum
         AND source_version.size_bytes = job.source_size_bytes
        JOIN data_storage_objects source_object
          ON source_object.id = source_version.storage_object_id
         AND source_object.deleted = 0
         AND source_object.delete_token = 0
         AND source_object.storage_state = 'OBJECT_STORED'
         AND LOWER(source_object.checksum) = LOWER(source_version.checksum)
         AND source_object.size_bytes = source_version.size_bytes
        JOIN data_storage_objects manifest_object
          ON manifest_object.id = artifact.manifest_storage_object_id
         AND manifest_object.deleted = 0
         AND manifest_object.delete_token = 0
         AND manifest_object.storage_state = 'OBJECT_STORED'
         AND manifest_object.checksum = artifact.manifest_checksum
         AND manifest_object.size_bytes = artifact.manifest_size_bytes
        JOIN visualization_bim_lw_component_projection_headers projection
          ON projection.artifact_set_id = artifact.id
         AND projection.status = 'COMPLETE'
         AND projection.completed_at IS NOT NULL
         AND projection.artifact_set_digest = artifact.artifact_set_digest
         AND projection.row_count = (
             SELECT COUNT(*)
             FROM visualization_bim_lw_component_projection_rows projection_row
             WHERE projection_row.artifact_set_id = artifact.id
         )
        JOIN visualization_bim_lw_artifact_slots slot
          ON slot.artifact_set_id = artifact.id
         AND slot.slot_code = 'THUMBNAIL_IMAGE'
         AND slot.verification_status = 'VERIFIED'
         AND slot.verified_at IS NOT NULL
         AND slot.content_type LIKE 'image/%'
        JOIN data_storage_objects thumbnail_object
          ON thumbnail_object.id = slot.storage_object_id
         AND thumbnail_object.deleted = 0
         AND thumbnail_object.delete_token = 0
         AND thumbnail_object.storage_state = 'OBJECT_STORED'
         AND thumbnail_object.checksum = slot.checksum
         AND thumbnail_object.size_bytes = slot.size_bytes
        WHERE pointer.project_id = :projectId
          AND pointer.file_id = :fileId
          AND pointer.revision_id = :revisionId
          AND pointer.desired_profile = 'BIM_VIEW'
          AND pointer.readiness_level = 'VISUAL'
          AND (
              SELECT COUNT(*)
              FROM visualization_bim_lw_artifact_slots verified_slot
              JOIN data_storage_objects verified_object
                ON verified_object.id = verified_slot.storage_object_id
               AND verified_object.deleted = 0
               AND verified_object.delete_token = 0
               AND verified_object.storage_state = 'OBJECT_STORED'
               AND verified_object.checksum = verified_slot.checksum
               AND verified_object.size_bytes = verified_slot.size_bytes
              WHERE verified_slot.artifact_set_id = artifact.id
                AND verified_slot.verification_status = 'VERIFIED'
                AND verified_slot.verified_at IS NOT NULL
          ) = 8
          AND projection.component_index_digest = (
              SELECT digest_slot.checksum
              FROM visualization_bim_lw_artifact_slots digest_slot
              WHERE digest_slot.artifact_set_id = artifact.id
                AND digest_slot.slot_code = 'COMPONENT_INDEX'
                AND digest_slot.verification_status = 'VERIFIED'
          )
          AND projection.properties_digest = (
              SELECT digest_slot.checksum
              FROM visualization_bim_lw_artifact_slots digest_slot
              WHERE digest_slot.artifact_set_id = artifact.id
                AND digest_slot.slot_code = 'PROPERTIES'
                AND digest_slot.verification_status = 'VERIFIED'
          )
          AND projection.relations_digest = (
              SELECT digest_slot.checksum
              FROM visualization_bim_lw_artifact_slots digest_slot
              WHERE digest_slot.artifact_set_id = artifact.id
                AND digest_slot.slot_code = 'RELATIONS'
                AND digest_slot.verification_status = 'VERIFIED'
          )
        ORDER BY pointer.pointer_epoch DESC, pointer.id DESC
        LIMIT 1
        """;

    private static final String FILE_PREVIEW_CURRENT_THUMBNAIL = """
        SELECT file.project_id,
               file.id AS file_id,
               revision.id AS revision_id,
               binding.object_version_id AS source_object_version_id,
               artifact.storage_object_id AS thumbnail_storage_object_id,
               artifact.id AS source_reference_id,
               COALESCE(NULLIF(artifact.content_type, ''), thumbnail_object.content_type)
                   AS content_type,
               artifact.checksum,
               artifact.size_bytes,
               artifact.updated_at
        FROM data_file_resources file
        JOIN data_file_revisions revision
          ON revision.project_id = file.project_id
         AND revision.file_id = file.id
         AND revision.id = file.current_revision_id
         AND revision.status = 'READY'
        JOIN data_file_revision_objects binding
          ON binding.project_id = revision.project_id
         AND binding.file_id = revision.file_id
         AND binding.revision_id = revision.id
         AND binding.current_read = 1
         AND binding.retired_at IS NULL
        JOIN data_file_object_versions source_version
          ON source_version.file_id = binding.file_id
         AND source_version.id = binding.object_version_id
         AND source_version.active = 1
         AND source_version.deleted = 0
         AND source_version.delete_token = 0
         AND source_version.storage_state = 'OBJECT_STORED'
         AND LOWER(source_version.checksum) = LOWER(revision.checksum)
         AND source_version.size_bytes = revision.size_bytes
        JOIN data_storage_objects source_object
          ON source_object.id = source_version.storage_object_id
         AND source_object.deleted = 0
         AND source_object.delete_token = 0
         AND source_object.storage_state = 'OBJECT_STORED'
         AND LOWER(source_object.checksum) = LOWER(source_version.checksum)
         AND source_object.size_bytes = source_version.size_bytes
        JOIN data_preview_artifacts artifact
          ON artifact.file_id = file.id
         AND artifact.source_object_version_id = binding.object_version_id
         AND artifact.artifact_type = 'THUMBNAIL'
         AND artifact.preview_status = 'AVAILABLE'
         AND artifact.storage_state = 'OBJECT_STORED'
         AND artifact.storage_object_id IS NOT NULL
         AND artifact.deleted = 0
         AND artifact.delete_token = 0
         AND (artifact.expires_at IS NULL OR artifact.expires_at > CURRENT_TIMESTAMP)
        JOIN data_storage_objects thumbnail_object
          ON thumbnail_object.id = artifact.storage_object_id
         AND thumbnail_object.deleted = 0
         AND thumbnail_object.delete_token = 0
         AND thumbnail_object.storage_state = 'OBJECT_STORED'
         AND LOWER(thumbnail_object.checksum) = LOWER(artifact.checksum)
         AND thumbnail_object.size_bytes = artifact.size_bytes
         AND COALESCE(NULLIF(artifact.content_type, ''), thumbnail_object.content_type)
             LIKE 'image/%'
        WHERE file.project_id = :projectId
          AND file.id = :fileId
          AND revision.id = :revisionId
          AND file.deleted = 0
          AND file.delete_token = 0
          AND file.logical_quarantine_record_id IS NULL
          AND UPPER(COALESCE(file.process_status, 'ACTIVE')) NOT IN (
              'ARCHIVED', 'QUARANTINED', 'DELETED',
              'DELETE_REQUESTED', 'PENDING_DELETE'
          )
        ORDER BY artifact.updated_at DESC, artifact.id DESC
        LIMIT 1
        """;

    private final NamedParameterJdbcTemplate jdbc;

    public AuthoritativeFileThumbnailResolver(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<FileThumbnailTarget> findCurrent(
        Long projectId,
        Long fileId,
        Long revisionId
    ) {
        if (projectId == null || projectId <= 0
            || fileId == null || fileId <= 0
            || revisionId == null || revisionId <= 0) {
            return Optional.empty();
        }
        Map<String, Object> params = Map.of(
            "projectId", projectId,
            "fileId", fileId,
            "revisionId", revisionId
        );
        List<FileThumbnailTarget> bim = jdbc.query(
            BIM_CURRENT_THUMBNAIL,
            params,
            (rs, rowNum) -> map(rs, FileThumbnailSource.BIM_LIGHTWEIGHT)
        );
        if (!bim.isEmpty()) {
            return Optional.of(bim.getFirst());
        }
        return jdbc.query(
            FILE_PREVIEW_CURRENT_THUMBNAIL,
            params,
            (rs, rowNum) -> map(rs, FileThumbnailSource.FILE_PREVIEW)
        ).stream().findFirst();
    }

    static String bimSql() {
        return BIM_CURRENT_THUMBNAIL;
    }

    static String filePreviewSql() {
        return FILE_PREVIEW_CURRENT_THUMBNAIL;
    }

    private static FileThumbnailTarget map(
        java.sql.ResultSet rs,
        FileThumbnailSource source
    ) throws java.sql.SQLException {
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new FileThumbnailTarget(
            rs.getLong("project_id"),
            rs.getLong("file_id"),
            rs.getLong("revision_id"),
            rs.getLong("source_object_version_id"),
            rs.getLong("thumbnail_storage_object_id"),
            source,
            rs.getLong("source_reference_id"),
            rs.getString("content_type"),
            rs.getString("checksum"),
            rs.getLong("size_bytes"),
            null,
            null,
            updatedAt == null ? null : updatedAt.toInstant()
        );
    }
}
