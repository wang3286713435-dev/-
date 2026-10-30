package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.number;
import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.require;

import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class SameContentReadRepairRepository {

    private final NamedParameterJdbcTemplate jdbc;

    SameContentReadRepairRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    Map<String, String> snapshot(long projectId, long fileId, long targetId, boolean lock) {
        var rows = jdbc.queryForList("""
            SELECT f.project_id, f.id file_id, f.asset_uuid, f.original_name file_name, f.file_kind,
              f.row_version file_row_version, f.current_revision_epoch, f.lifecycle_epoch,
              f.source_state file_source_state, f.process_status file_process_status,
              f.size_bytes file_size, f.checksum file_checksum,
              r.id revision_id, r.revision_no, r.status revision_status,
              r.size_bytes revision_size, r.checksum revision_checksum,
              binding.id binding_id, binding.object_version_id old_version_id,
              old.active old_version_active, old.storage_state old_version_state,
              old.migration_status old_migration_status, old.size_bytes old_version_size,
              old.checksum old_version_checksum, old.storage_object_id old_object_id,
              old_object.size_bytes old_object_size, old_object.checksum old_object_checksum,
              target.id target_version_id, target.active target_version_active,
              target.storage_state target_version_state, target.migration_status target_migration_status,
              target.size_bytes target_version_size, target.checksum target_version_checksum,
              target.storage_object_id target_object_id, target_object.storage_state target_object_state,
              target_object.size_bytes target_object_size, target_object.checksum target_object_checksum,
              target_object.provider target_provider, target_object.bucket target_bucket,
              target_object.object_key target_key, target_object.object_version target_physical_version,
              target_object.etag target_etag,
              source.id source_id, source.mapping_id, source.row_version source_row_version,
              source.asset_uuid source_asset_uuid,
              source.source_locator, source.source_path_digest, source.source_state,
              source.authority_mode source_authority, source.content_state, source.stable_observation_count,
              source.size_bytes source_size, source.source_mtime_millis source_mtime,
              mapping.nas_path mapping_root, mapping.updated_at mapping_updated_at,
              (SELECT COUNT(*) FROM data_file_source_bindings s
                WHERE s.file_id=f.id AND s.deleted=0 AND s.source_state<>'SOURCE_RETIRED') source_count,
              (SELECT COUNT(*) FROM data_file_revision_objects b
                WHERE b.project_id=f.project_id AND b.file_id=f.id AND b.revision_id=r.id
                  AND b.current_read=1 AND b.retired_at IS NULL) current_binding_count,
              (SELECT COUNT(*) FROM data_file_revision_objects b
                WHERE b.object_version_id=target.id) target_binding_count,
              (SELECT COUNT(*) FROM data_model_integrations model WHERE model.model_file_id=f.id)
                + (SELECT COUNT(*) FROM visualization_bim_lw_jobs job WHERE job.file_id=f.id)
                AS protected_model_references
            FROM data_file_resources f
            JOIN core_projects p ON p.id=f.project_id AND p.deleted=0 AND p.status='ACTIVE'
            JOIN data_file_revisions r ON r.id=f.current_revision_id
              AND r.file_id=f.id AND r.project_id=f.project_id
            JOIN data_file_revision_objects binding ON binding.project_id=f.project_id
              AND binding.file_id=f.id AND binding.revision_id=r.id
              AND binding.current_read=1 AND binding.retired_at IS NULL
            JOIN data_file_object_versions old ON old.id=binding.object_version_id AND old.file_id=f.id
              AND old.deleted=0 AND old.delete_token=0
            JOIN data_storage_objects old_object ON old_object.id=old.storage_object_id
              AND old_object.deleted=0 AND old_object.delete_token=0
            JOIN data_file_object_versions target ON target.id=:targetId AND target.file_id=f.id
              AND target.deleted=0 AND target.delete_token=0
            JOIN data_storage_objects target_object ON target_object.id=target.storage_object_id
              AND target_object.deleted=0 AND target_object.delete_token=0
            JOIN data_file_source_bindings source ON source.project_id=f.project_id
              AND source.file_id=f.id AND source.deleted=0 AND source.source_state<>'SOURCE_RETIRED'
            JOIN data_asset_project_path_mappings mapping ON mapping.id=source.mapping_id
              AND mapping.project_id=f.project_id AND mapping.enabled=1 AND mapping.deleted=0
              AND mapping.provider_code='NAS'
            WHERE f.project_id=:projectId AND f.id=:fileId AND f.deleted=0 AND f.delete_token=0
              AND f.logical_quarantine_record_id IS NULL
            """ + (lock ? " FOR UPDATE" : ""), new MapSqlParameterSource()
            .addValue("projectId", projectId).addValue("fileId", fileId).addValue("targetId", targetId));
        require(rows.size() == 1, "READ_REPAIR_IDENTITY_NOT_FOUND_OR_AMBIGUOUS");
        Map<String, String> state = new TreeMap<>();
        rows.getFirst().forEach((key, value) -> state.put(key.toLowerCase(java.util.Locale.ROOT),
            value == null ? "" : value.toString()));
        return state;
    }

    void advanceReadEpochs(Map<String, String> before, long actorId) {
        int changed = jdbc.update("""
            UPDATE data_file_resources
            SET row_version=row_version+1, current_revision_epoch=current_revision_epoch+1,
              lifecycle_epoch=lifecycle_epoch+1, updated_by=:actorId
            WHERE id=:fileId AND project_id=:projectId AND current_revision_id=:revisionId
              AND row_version=:rowVersion AND current_revision_epoch=:currentEpoch
              AND lifecycle_epoch=:lifecycleEpoch AND deleted=0 AND delete_token=0
            """, parameters(before).addValue("actorId", actorId));
        require(changed == 1, "READ_REPAIR_FILE_CHANGED");
        // Fixed and current tickets must not silently resolve against a different binding.
        for (String table : new String[] {"data_file_access_tickets", "visualization_artifact_tickets"}) {
            jdbc.update("UPDATE " + table + " SET status='REVOKED' WHERE project_id=:projectId"
                + " AND file_id=:fileId AND status='ACTIVE'", parameters(before));
        }
    }

    void restoreBinding(Map<String, String> before, Map<String, String> after) {
        var params = parameters(before).addValue("newBindingId", number(after, "binding_id"))
            .addValue("oldBindingId", number(before, "binding_id"))
            .addValue("newVersionId", number(before, "target_version_id"))
            .addValue("oldVersionId", number(before, "old_version_id"));
        int retired = jdbc.update("""
            UPDATE data_file_revision_objects SET current_read=0, retired_at=CURRENT_TIMESTAMP
            WHERE id=:newBindingId AND project_id=:projectId AND file_id=:fileId
              AND revision_id=:revisionId AND object_version_id=:newVersionId
              AND current_read=1 AND retired_at IS NULL
            """, params);
        require(retired == 1, "READ_REPAIR_ROLLBACK_CHANGED");
        int restored = jdbc.update("""
            UPDATE data_file_revision_objects SET current_read=1, retired_at=NULL
            WHERE id=:oldBindingId AND project_id=:projectId AND file_id=:fileId
              AND revision_id=:revisionId AND object_version_id=:oldVersionId
              AND current_read=0 AND retired_at IS NOT NULL
            """, params);
        require(restored == 1, "READ_REPAIR_ROLLBACK_CHANGED");
    }

    private static MapSqlParameterSource parameters(Map<String, String> state) {
        return new MapSqlParameterSource().addValue("projectId", number(state, "project_id"))
            .addValue("fileId", number(state, "file_id"))
            .addValue("revisionId", number(state, "revision_id"))
            .addValue("rowVersion", number(state, "file_row_version"))
            .addValue("currentEpoch", number(state, "current_revision_epoch"))
            .addValue("lifecycleEpoch", number(state, "lifecycle_epoch"));
    }
}
