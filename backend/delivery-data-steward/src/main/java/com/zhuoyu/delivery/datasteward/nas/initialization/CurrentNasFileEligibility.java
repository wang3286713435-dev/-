package com.zhuoyu.delivery.datasteward.nas.initialization;

/** The same indexed inventory evidence is used in lists and at read time; f is the file resource alias. */
public final class CurrentNasFileEligibility {
    private CurrentNasFileEligibility() {}
    static final String SOURCES = """
        FROM data_nas_initialization_roots nr
        JOIN core_projects np ON np.id=nr.project_id AND np.deleted=0 AND np.status='ACTIVE'
        JOIN data_asset_project_path_mappings nm ON nm.id=nr.mapping_id AND nm.project_id=nr.project_id
          AND nm.enabled=1 AND nm.deleted=0 AND nm.provider_code='NAS'
        JOIN data_nas_initialization_runs run ON run.project_id=nr.project_id AND run.generation=nr.latest_generation
          AND run.root_identity_digest=nr.root_identity_digest
        JOIN data_nas_intake_inventory ni ON ni.run_handle=run.run_handle AND ni.inventory_pass='COMPLETE'
        JOIN data_nas_intake_entries ne ON ne.run_handle=ni.run_handle AND ne.scan_epoch=ni.scan_epoch
        JOIN data_file_source_bindings nb ON nb.file_id=ne.file_id AND nb.project_id=nr.project_id
          AND nb.mapping_id=nr.mapping_id AND nb.source_provider='NAS' AND nb.deleted=0 AND nb.delete_token=0
          AND nb.authority_mode='NAS_SOURCE' AND nb.source_state='SOURCE_ACTIVE' AND nb.stable_observation_count>=2
          AND nb.content_state IN ('NEW_CONTENT_READY','CONTENT_CHANGE_READY','IN_SYNC')
          AND nb.source_file_key_digest=ne.source_identity AND nb.size_bytes=ne.size_bytes
          AND nb.source_mtime_millis=ne.modified_epoch_second*1000+FLOOR(ne.modified_nano/1000000)
        """;
    static final String MATCH = """
        nr.project_id=f.project_id AND ne.file_id=f.id AND nb.asset_uuid=f.asset_uuid
        AND f.deleted=0 AND f.current_revision_id IS NULL AND f.logical_quarantine_record_id IS NULL
        AND f.source_type='NAS' AND f.source_state='SOURCE_ACTIVE'
        AND f.process_status IN ('CONTENT_VERIFICATION_PENDING','PROCESSED') AND f.review_status<>'REJECTED'
        AND ne.entry_kind='FILE' AND ne.exclusion_reason IS NULL AND ne.source_identity IS NOT NULL
        AND ne.publication_state IN ('REGISTERED','WAITING','FAILED')
        AND NOT EXISTS (SELECT 1 FROM data_nas_intake_entries denied WHERE denied.file_id=ne.file_id
          AND denied.source_identity=ne.source_identity AND denied.size_bytes=ne.size_bytes
          AND denied.modified_epoch_second=ne.modified_epoch_second AND denied.modified_nano=ne.modified_nano
          AND (denied.publication_state='SECURITY_BLOCKED' OR denied.failure_code IN
            ('STORAGE_CONTENT_SAFETY_REJECTED','STORAGE_CONTENT_SCAN_ENCRYPTED','NAS_INTAKE_CONTENT_ENCRYPTED')))
        """;
    public static final String SQL = "(EXISTS (SELECT 1 " + SOURCES + " WHERE " + MATCH + "))";
}
