package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeRepository;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Only sealed two-pass intake inventories may move a source or advance its missing observation. */
@Service
public final class NasCompletedInventoryReconciler {
    private final NamedParameterJdbcTemplate jdbc;
    private final DynamicNasSourceBindingService bindings;
    private final ProjectChangeRepository events;
    public NasCompletedInventoryReconciler(NamedParameterJdbcTemplate jdbc,DynamicNasSourceBindingService bindings,ProjectChangeRepository events) {
        this.jdbc=jdbc;this.bindings=bindings;this.events=events;
    }
    private void requireComplete(long project,long mapping,String run,long epoch) {
        if(!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw NasInitializationRepository.conflict("NAS_INTAKE_TRANSACTION_REQUIRED");
        Boolean complete=jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_intake_inventory inventory
              JOIN data_nas_initialization_runs run ON run.run_handle=inventory.run_handle AND run.project_id=:project
              JOIN data_nas_initialization_roots root ON root.project_id=run.project_id AND root.latest_generation=run.generation AND root.mapping_id=:mapping
              WHERE inventory.run_handle=:run AND inventory.scan_epoch=:epoch AND inventory.inventory_pass='COMPLETE'
                AND run.status='RUNNING')
            """,Map.of("project",project,"mapping",mapping,"run",run,"epoch",epoch),Boolean.class);
        if(!Boolean.TRUE.equals(complete))throw NasInitializationRepository.conflict("NAS_INTAKE_INVENTORY_NOT_COMPLETE");
    }
    void relocateIfProven(long project,long actor,PathMappingResponse mapping,NasIntakeInventoryRepository.WorkEntry entry) {
        if(!"FILE".equals(entry.kind()))return;
        requireComplete(project,mapping.id(),entry.runHandle(),entry.scanEpoch());
        String locator=Path.of(mapping.nasPath()).resolve(entry.relativePath()).toString();
        String digest=NasInitializationApplicationService.digest(locator);
        var params=new MapSqlParameterSource("project",project).addValue("mapping",mapping.id())
            .addValue("identity",entry.identity()).addValue("run",entry.runHandle()).addValue("epoch",entry.scanEpoch())
            .addValue("locator",locator).addValue("digest",digest).addValue("root",mapping.nasPath()).addValue("actor",actor);
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_file_source_bindings WHERE project_id=:project AND mapping_id=:mapping
              AND source_path_digest=:digest AND source_state<>'SOURCE_RETIRED' AND deleted=0)
            """,params,Boolean.class)))return;
        var candidates=jdbc.queryForList("""
            SELECT binding.id,binding.file_id,binding.asset_uuid,binding.row_version,binding.source_path_digest,binding.source_locator
            FROM data_file_source_bindings binding JOIN data_file_resources file ON file.id=binding.file_id
              AND file.project_id=binding.project_id AND file.deleted=0 AND file.logical_quarantine_record_id IS NULL
            WHERE binding.project_id=:project AND binding.mapping_id=:mapping AND binding.deleted=0
              AND binding.source_state<>'SOURCE_RETIRED' AND binding.authority_mode='NAS_SOURCE'
              AND binding.source_file_key_digest=:identity
              AND LEFT(binding.source_locator,CHAR_LENGTH(CONCAT(TRIM(TRAILING '/' FROM :root),'/')))=CONCAT(TRIM(TRAILING '/' FROM :root),'/')
            ORDER BY binding.id FOR UPDATE
            """,params);
        if(candidates.isEmpty())return; // No identity proof: import a distinct asset, preserving old history.
        long observed=jdbc.queryForObject("""
            SELECT COUNT(*) FROM data_nas_intake_entries WHERE run_handle=:run AND scan_epoch=:epoch
              AND entry_kind='FILE' AND exclusion_reason IS NULL AND source_identity=:identity
            """,params,Long.class);
        if(candidates.size()!=1 || observed!=1) {
            bindings.recordInventoryIdentityAmbiguity(mapping,entry.identity(),digest,entry.sizeBytes(),entry.modifiedAt().toEpochMilli(),actor);
            return;
        }
        var candidate=candidates.getFirst();
        params.addValue("oldLocator",candidate.get("source_locator"));
        boolean oldPresent=Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_intake_entries WHERE run_handle=:run AND scan_epoch=:epoch
              AND path_digest=SHA2(SUBSTRING(:oldLocator,CHAR_LENGTH(TRIM(TRAILING '/' FROM :root))+2),256))
            """,params,Boolean.class));
        if(oldPresent) {
            bindings.recordInventoryIdentityAmbiguity(mapping,entry.identity(),digest,entry.sizeBytes(),entry.modifiedAt().toEpochMilli(),actor);
            return;
        }
        // The same identity must also have appeared in a prior fully published inventory of this project.
        params.addValue("file",candidate.get("file_id"));
        boolean proven=Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_intake_entries entry
              JOIN data_nas_intake_inventory inventory ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
              JOIN data_nas_initialization_runs run ON run.run_handle=entry.run_handle AND run.project_id=:project AND run.status='COMPLETED'
              WHERE entry.file_id=:file AND entry.source_identity=:identity AND entry.publication_state='VERIFIED'
                AND inventory.inventory_pass='COMPLETE')
            """,params,Boolean.class));
        if(!proven) {
            bindings.recordInventoryIdentityAmbiguity(mapping,entry.identity(),digest,entry.sizeBytes(),entry.modifiedAt().toEpochMilli(),actor);
            return;
        }
        params.addValue("id",candidate.get("id")).addValue("version",candidate.get("row_version"))
            .addValue("name",Path.of(entry.relativePath()).getFileName().toString());
        int changed=jdbc.update("""
            UPDATE data_file_source_bindings SET source_locator=:locator,source_path_digest=:digest,
              row_version=row_version+1,updated_by=:actor
            WHERE id=:id AND row_version=:version AND source_state<>'SOURCE_RETIRED' AND deleted=0
            """,params);
        if(changed!=1)throw NasInitializationRepository.conflict("NAS_SOURCE_BINDING_CONCURRENT_UPDATE");
        jdbc.update("""
            UPDATE data_file_resources SET original_name=:name,storage_uri=CONCAT('nas://',:locator),
              storage_key=:locator,source_path_digest=:digest,updated_by=:actor
            WHERE id=:file AND project_id=:project AND deleted=0
            """,params);
        events.appendCommandEvent(project,"FILE_CHANGED","FILE",candidate.get("asset_uuid").toString(),"nas.sync.relocated",actor,
            "nas-sync:"+entry.runHandle()+":"+entry.scanEpoch()+":move:"+candidate.get("id"));
    }

    MissingPage observeMissing(long project,long actor,PathMappingResponse mapping,String run,long epoch,long after) {
        requireComplete(project,mapping.id(),run,epoch);
        var params=new MapSqlParameterSource("project",project).addValue("mapping",mapping.id()).addValue("run",run)
            .addValue("epoch",epoch).addValue("root",mapping.nasPath()).addValue("after",after).addValue("actor",actor);
        var missing=jdbc.queryForList("""
            SELECT binding.id,binding.file_id,binding.asset_uuid,binding.row_version,binding.missing_count,
              (file.source_state='SOURCE_MISSING_CANDIDATE' AND file.source_state_updated_at<=TIMESTAMPADD(HOUR,-24,CURRENT_TIMESTAMP)) AS aged
            FROM data_file_source_bindings binding JOIN data_file_resources file ON file.id=binding.file_id
              AND file.project_id=binding.project_id AND file.deleted=0 AND file.logical_quarantine_record_id IS NULL
            WHERE binding.project_id=:project AND binding.mapping_id=:mapping AND binding.id>:after
              AND binding.deleted=0 AND binding.source_provider='NAS' AND binding.authority_mode='NAS_SOURCE'
              AND binding.source_state<>'SOURCE_RETIRED'
              AND LEFT(binding.source_locator,CHAR_LENGTH(CONCAT(TRIM(TRAILING '/' FROM :root),'/')))=CONCAT(TRIM(TRAILING '/' FROM :root),'/')
              AND NOT EXISTS(SELECT 1 FROM data_nas_intake_entries entry WHERE entry.run_handle=:run AND entry.scan_epoch=:epoch
                AND entry.path_digest=SHA2(SUBSTRING(binding.source_locator,CHAR_LENGTH(TRIM(TRAILING '/' FROM :root))+2),256))
              AND NOT EXISTS(SELECT 1 FROM data_nas_intake_entries excluded WHERE excluded.run_handle=:run AND excluded.scan_epoch=:epoch
                AND excluded.exclusion_reason IS NOT NULL AND
                  LEFT(binding.source_locator,CHAR_LENGTH(CONCAT(TRIM(TRAILING '/' FROM :root),'/',excluded.relative_path,'/')))
                    =CONCAT(TRIM(TRAILING '/' FROM :root),'/',excluded.relative_path,'/'))
            ORDER BY binding.id LIMIT 100 FOR UPDATE
            """,params);
        long cursor=after;
        for(var row:missing) {
            long id=((Number)row.get("id")).longValue();cursor=id;
            int count=((Number)row.get("missing_count")).intValue()+1;
            boolean aged=Boolean.TRUE.equals(row.get("aged")) || row.get("aged") instanceof Number n && n.intValue()==1;
            boolean retire=count>=2 && aged;
            params.addValue("id",id).addValue("file",row.get("file_id")).addValue("version",row.get("row_version"))
                .addValue("count",count).addValue("state",retire?"SOURCE_RETIRED":"SOURCE_MISSING_CANDIDATE");
            int changed=jdbc.update("""
                UPDATE data_file_source_bindings SET source_state=:state,missing_count=:count,content_state='SOURCE_BLOCKED',
                  row_version=row_version+1,updated_by=:actor WHERE id=:id AND row_version=:version AND deleted=0
                """,params);
            if(changed!=1)throw NasInitializationRepository.conflict("NAS_SOURCE_BINDING_CONCURRENT_UPDATE");
            jdbc.update("""
                UPDATE data_file_resources SET source_state_updated_at=CASE WHEN source_state='SOURCE_MISSING_CANDIDATE'
                    THEN source_state_updated_at ELSE CURRENT_TIMESTAMP END,
                  source_state=:state,source_missing_count=:count,updated_by=:actor
                WHERE id=:file AND project_id=:project AND deleted=0
                """,params);
            if(retire)jdbc.update("""
                UPDATE data_file_resources SET deleted=1,delete_token=id,process_status='DELETED',updated_by=:actor
                WHERE id=:file AND project_id=:project AND deleted=0 AND source_state='SOURCE_RETIRED'
                """,params);
            events.appendCommandEvent(project,"FILE_CHANGED","FILE",row.get("asset_uuid").toString(),
                retire?"nas.sync.source-retired":"nas.sync.source-missing",actor,"nas-sync:"+run+":"+epoch+":missing:"+id);
        }
        return new MissingPage(cursor,missing.size()==100);
    }
    /** Leaves only NAS-owned, historically published empty leaves; repeated quanta work towards the root. */
    int retireMissingDirectories(long project,long actor,PathMappingResponse mapping,String run,long epoch) {
        requireComplete(project,mapping.id(),run,epoch);
        var params=new MapSqlParameterSource("project",project).addValue("mapping",mapping.id()).addValue("run",run)
            .addValue("epoch",epoch).addValue("actor",actor);
        var rows=jdbc.queryForList("""
            SELECT directory.id,directory.row_version FROM data_nas_directory_records directory
            JOIN data_nas_initialization_roots root ON root.project_id=directory.project_id AND root.mapping_id=:mapping
            WHERE directory.project_id=:project AND directory.root_node=0 AND directory.directory_mode='LEGACY_NAS'
              AND directory.status='ACTIVE' AND directory.deleted=0
              AND NOT EXISTS(SELECT 1 FROM data_file_resources file WHERE file.project_id=:project
                AND file.logical_directory_id=directory.id AND file.deleted=0)
              AND NOT EXISTS(SELECT 1 FROM data_nas_directory_records child WHERE child.project_id=:project
                AND child.parent_id=directory.id AND child.deleted=0 AND child.status='ACTIVE')
              AND NOT EXISTS(SELECT 1 FROM data_nas_intake_entries current_entry WHERE current_entry.run_handle=:run
                AND current_entry.scan_epoch=:epoch AND current_entry.path_digest=directory.relative_path_hash)
              AND NOT EXISTS(SELECT 1 FROM data_nas_intake_entries excluded WHERE excluded.run_handle=:run AND excluded.scan_epoch=:epoch
                AND excluded.exclusion_reason IS NOT NULL AND LEFT(directory.relative_path,CHAR_LENGTH(excluded.relative_path)+1)=CONCAT(excluded.relative_path,'/'))
              AND EXISTS(SELECT 1 FROM data_nas_initialization_runs seen
                JOIN data_nas_intake_inventory seen_inventory ON seen_inventory.run_handle=seen.run_handle AND seen_inventory.inventory_pass='COMPLETE'
                JOIN data_nas_intake_entries seen_entry ON seen_entry.run_handle=seen.run_handle
                  AND seen_entry.scan_epoch=seen_inventory.scan_epoch AND seen_entry.entry_kind='DIRECTORY'
                  AND seen_entry.path_digest=directory.relative_path_hash AND seen_entry.publication_state='VERIFIED'
                WHERE seen.project_id=:project AND seen.status='COMPLETED' AND seen.root_identity_digest=root.root_identity_digest)
              AND EXISTS(SELECT 1 FROM data_nas_initialization_runs absent
                JOIN data_nas_intake_inventory absent_inventory ON absent_inventory.run_handle=absent.run_handle AND absent_inventory.inventory_pass='COMPLETE'
                WHERE absent.project_id=:project AND absent.status='COMPLETED' AND absent.root_identity_digest=root.root_identity_digest
                  AND absent.updated_at<=TIMESTAMPADD(HOUR,-24,CURRENT_TIMESTAMP)
                  AND NOT EXISTS(SELECT 1 FROM data_nas_intake_entries old_entry WHERE old_entry.run_handle=absent.run_handle
                    AND old_entry.scan_epoch=absent_inventory.scan_epoch AND old_entry.path_digest=directory.relative_path_hash)
                  AND NOT EXISTS(SELECT 1 FROM data_nas_intake_entries old_excluded WHERE old_excluded.run_handle=absent.run_handle
                    AND old_excluded.scan_epoch=absent_inventory.scan_epoch AND old_excluded.exclusion_reason IS NOT NULL
                    AND LEFT(directory.relative_path,CHAR_LENGTH(old_excluded.relative_path)+1)=CONCAT(old_excluded.relative_path,'/'))
                  AND NOT EXISTS(SELECT 1 FROM data_nas_initialization_runs later
                    JOIN data_nas_intake_inventory later_inventory ON later_inventory.run_handle=later.run_handle AND later_inventory.inventory_pass='COMPLETE'
                    JOIN data_nas_intake_entries later_entry ON later_entry.run_handle=later.run_handle
                      AND later_entry.scan_epoch=later_inventory.scan_epoch AND later_entry.path_digest=directory.relative_path_hash
                    WHERE later.project_id=:project AND later.status='COMPLETED' AND later.generation>absent.generation))
            ORDER BY CHAR_LENGTH(directory.relative_path) DESC,directory.id LIMIT 100 FOR UPDATE
            """,params);
        for(var row:rows) {
            params.addValue("id",row.get("id")).addValue("version",row.get("row_version"));
            if(jdbc.update("""
                UPDATE data_nas_directory_records SET deleted=1,delete_token=id,status='DELETED',row_version=row_version+1,updated_by=:actor
                WHERE id=:id AND project_id=:project AND row_version=:version AND root_node=0 AND directory_mode='LEGACY_NAS' AND deleted=0
                """,params)!=1)throw NasInitializationRepository.conflict("NAS_INTAKE_DIRECTORY_CHANGED");
            events.appendCommandEvent(project,"DIRECTORY_CHANGED","DIRECTORY",row.get("id").toString(),"nas.sync.directory-retired",actor,
                "nas-sync:"+run+":"+epoch+":directory:"+row.get("id"));
        }
        return rows.size();
    }
    record MissingPage(long cursor,boolean more) {}
}
