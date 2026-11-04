package com.zhuoyu.delivery.datasteward.nas.initialization;

import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository.conflict;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.InventoryCheckpointCodec;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.*;
import com.zhuoyu.delivery.shared.contract.nas.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;

/** Private inventory persistence. Every method runs inside initialization.withLease. */
@Repository
public class NasIntakeInventoryRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final NasInitializationRepository runs;
    public NasIntakeInventoryRepository(NamedParameterJdbcTemplate jdbc, NasInitializationRepository runs) {
        this.jdbc=jdbc; this.runs=runs;
    }
    State loadOrCreate(NasInitializationLease lease, AdmittedRoot root, ResumableNasInventoryReader reader) {
        var rows=jdbc.query("SELECT * FROM data_nas_intake_inventory WHERE run_handle=:run FOR UPDATE",
            Map.of("run",lease.runHandle()),(rs,i)-> {
                byte[] bytes=rs.getBytes("checkpoint_payload");
                if(!hash(bytes).equals(rs.getString("checkpoint_digest"))) throw conflict("NAS_INTAKE_CHECKPOINT_CORRUPT");
                var checkpoint=InventoryCheckpointCodec.decode(bytes);
                if(!checkpoint.pass().name().equals(rs.getString("inventory_pass"))) throw conflict("NAS_INTAKE_CHECKPOINT_CORRUPT");
                return new State(rs.getLong("scan_epoch"),rs.getLong("page_sequence"),checkpoint);
            });
        if(rows.size()>1) throw conflict("NAS_INTAKE_CHECKPOINT_CORRUPT");
        if(!rows.isEmpty()) return rows.getFirst();
        var checkpoint=reader.begin(root);
        byte[] bytes=InventoryCheckpointCodec.encode(checkpoint);
        jdbc.update("""
            INSERT INTO data_nas_intake_inventory(run_handle,checkpoint_payload,checkpoint_digest,inventory_pass)
            VALUES(:run,:payload,:digest,'ENUMERATE')
            """,new MapSqlParameterSource("run",lease.runHandle()).addValue("payload",bytes).addValue("digest",hash(bytes)));
        return new State(1,0,checkpoint);
    }

    java.util.List<WorkEntry> work(String run, String state, int limit) {
        if(limit<1 || limit>50 || !java.util.Set.of("PENDING","REGISTERED","WAITING","FAILED").contains(state))
            throw new IllegalArgumentException("Invalid private work page");
        return jdbc.query("""
            SELECT entry.* FROM data_nas_intake_entries entry
            JOIN data_nas_intake_inventory inventory ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
            WHERE entry.run_handle=:run AND inventory.inventory_pass='COMPLETE' AND entry.publication_state=:state
              AND (entry.retry_after IS NULL OR entry.retry_after<=CURRENT_TIMESTAMP(6))
            ORDER BY entry.entry_sequence LIMIT :limit
            """,Map.of("run",run,"state",state,"limit",limit),(rs,i)->new WorkEntry(rs.getString("run_handle"),rs.getLong("scan_epoch"),
                rs.getString("path_digest"),rs.getString("relative_path"),rs.getString("entry_kind"),rs.getLong("size_bytes"),
                java.time.Instant.ofEpochSecond(rs.getLong("modified_epoch_second"),rs.getInt("modified_nano")),
                rs.getString("source_identity"),rs.getObject("file_id",Long.class),rs.getInt("effective_failures")));
    }

    void registered(WorkEntry entry, Long fileId) {
        int changed=jdbc.update("""
            UPDATE data_nas_intake_entries SET publication_state=:state,file_id=:file
            WHERE run_handle=:run AND scan_epoch=:epoch AND path_digest=:path AND publication_state='PENDING'
            """,parameters(entry).addValue("file",fileId).addValue("state",fileId==null?"VERIFIED":"REGISTERED"));
        if(changed!=1) throw conflict("NAS_INTAKE_ENTRY_CHANGED");
    }

    void verified(WorkEntry entry) {
        int changed=jdbc.update("""
            UPDATE data_nas_intake_entries SET publication_state='VERIFIED',failure_code=NULL,retry_after=NULL
            WHERE run_handle=:run AND scan_epoch=:epoch AND path_digest=:path AND publication_state IN ('REGISTERED','WAITING')
                AND file_id=:file
            """,parameters(entry).addValue("file",entry.fileId()));
        if(changed!=1) throw conflict("NAS_INTAKE_ENTRY_CHANGED");
    }

    void fileFailure(WorkEntry entry,String code,NasIntakeFailurePolicy.Decision decision) {
        String safe=code!=null&&code.matches("[A-Z0-9_]{1,80}")?code:"NAS_INTAKE_PROCESSING_FAILED";
        int changed=jdbc.update("""
            UPDATE data_nas_intake_entries SET publication_state=:state,failure_code=:code,
                effective_failures=effective_failures+:consume,retry_after=TIMESTAMPADD(SECOND,:delay,CURRENT_TIMESTAMP(6))
            WHERE run_handle=:run AND scan_epoch=:epoch AND path_digest=:path AND file_id=:file
              AND publication_state IN ('REGISTERED','WAITING') AND effective_failures=:failures
            """,parameters(entry).addValue("state",decision.state()).addValue("code",safe)
                .addValue("consume",decision.consumeFailure()?1:0).addValue("delay",decision.delaySeconds())
                .addValue("file",entry.fileId()).addValue("failures",entry.failures()));
        if(changed!=1) throw conflict("NAS_INTAKE_ENTRY_CHANGED");
    }

    boolean pendingRetry(String run) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_intake_entries entry JOIN data_nas_intake_inventory inventory
              ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
              WHERE entry.run_handle=:run AND entry.publication_state='WAITING')
            """,Map.of("run",run),Boolean.class));
    }

    boolean terminalFailure(String run) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM data_nas_intake_entries entry JOIN data_nas_intake_inventory inventory
              ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
              WHERE entry.run_handle=:run AND entry.publication_state IN ('FAILED','SECURITY_BLOCKED'))
            """,Map.of("run",run),Boolean.class));
    }

    void waitForRetry(String run) {
        jdbc.update("""
            UPDATE data_nas_intake_inventory SET retry_after=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)) WHERE run_handle=:run
            """,Map.of("run",run));
    }

    NasInitializationProgress progress(String run) {
        var totals=jdbc.queryForMap("""
            SELECT COUNT(*) observed,COALESCE(SUM(entry_kind='FILE' AND exclusion_reason IS NULL),0) eligible,
              COALESCE(SUM(exclusion_reason IS NOT NULL),0) excluded,
              COALESCE(SUM(entry_kind='FILE' AND publication_state='VERIFIED'),0) verified,
              COALESCE(SUM(entry_kind='FILE' AND exclusion_reason IS NULL
                AND publication_state IN ('FAILED','SECURITY_BLOCKED')),0) problem,
              COALESCE(SUM(CASE WHEN entry_kind='FILE' AND exclusion_reason IS NULL THEN size_bytes ELSE 0 END),0) bytes,
              COALESCE(SUM(CASE WHEN entry_kind='FILE' AND publication_state='VERIFIED' THEN size_bytes ELSE 0 END),0) verifiedBytes
            FROM data_nas_intake_entries entry JOIN data_nas_intake_inventory inventory
              ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
            WHERE entry.run_handle=:run AND inventory.inventory_pass='COMPLETE'
            """,Map.of("run",run));
        long files=number(totals,"eligible"),bytes=number(totals,"bytes"),verified=number(totals,"verified"),verifiedBytes=number(totals,"verifiedBytes");
        return new NasInitializationProgress(number(totals,"observed"),files,verified,verified,number(totals,"excluded"),0,
            number(totals,"problem"),bytes,verifiedBytes,true,files,bytes,null);
    }

    void failure(String run,String code,boolean retry) {
        if(code==null || !code.matches("[A-Z0-9_]{1,80}")) code="NAS_INTAKE_PROCESSING_FAILED";
        jdbc.update("""
            UPDATE data_nas_intake_inventory SET last_failure_code=:code,
              retry_after=CASE WHEN :retry THEN TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)) ELSE NULL END
            WHERE run_handle=:run
            """,Map.of("run",run,"code",code,"retry",retry));
    }

    long epoch(String run) {
        var rows=jdbc.queryForList("SELECT scan_epoch FROM data_nas_intake_inventory WHERE run_handle=:run",Map.of("run",run),Long.class);
        return rows.isEmpty()?1:rows.getFirst();
    }

    void verifyCanonical(String run,long project) {
        Long invalid=jdbc.queryForObject("""
            SELECT COUNT(*) FROM data_nas_intake_entries entry JOIN data_nas_intake_inventory inventory
              ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
            LEFT JOIN data_file_resources file ON file.id=entry.file_id AND file.project_id=:project AND file.deleted=0
              AND file.logical_quarantine_record_id IS NULL
            LEFT JOIN data_file_revisions revision ON revision.id=file.current_revision_id AND revision.project_id=file.project_id
              AND revision.file_id=file.id AND revision.status='READY'
            LEFT JOIN data_file_revision_objects binding ON binding.revision_id=revision.id AND binding.project_id=file.project_id
              AND binding.file_id=file.id AND binding.current_read=1 AND binding.retired_at IS NULL
            LEFT JOIN data_file_object_versions version ON version.id=binding.object_version_id AND version.file_id=file.id
              AND version.active=1 AND version.deleted=0
            LEFT JOIN data_storage_objects object ON object.id=version.storage_object_id AND object.deleted=0
            WHERE entry.run_handle=:run AND entry.entry_kind='FILE' AND entry.exclusion_reason IS NULL
              AND (entry.publication_state<>'VERIFIED' OR file.id IS NULL OR revision.id IS NULL OR version.id IS NULL
                OR object.id IS NULL OR revision.size_bytes<>entry.size_bytes OR version.size_bytes<>entry.size_bytes
                OR object.size_bytes<>entry.size_bytes OR revision.checksum<>version.checksum OR version.checksum<>object.checksum)
            """,Map.of("run",run,"project",project),Long.class);
        if(invalid==null || invalid!=0) throw conflict("NAS_INTAKE_CANONICAL_NOT_READY");
    }

    void saveManifest(String run,com.zhuoyu.delivery.datasteward.storage.StorageService.NasDirectoryManifest manifest) {
        int changed=jdbc.update("""
            UPDATE data_nas_intake_inventory SET manifest_bucket=:bucket,manifest_object_key=:key,manifest_checksum=:checksum,
                manifest_size_bytes=:size WHERE run_handle=:run AND inventory_pass='COMPLETE'
            """,new MapSqlParameterSource("run",run).addValue("bucket",manifest.bucket()).addValue("key",manifest.objectKey())
                .addValue("checksum",manifest.checksum()).addValue("size",manifest.sizeBytes()));
        if(changed!=1) throw conflict("NAS_INTAKE_CHECKPOINT_CHANGED");
    }

    java.util.List<Map<String,Object>> manifestPage(String run,long after,int limit) {
        return jdbc.queryForList("""
            SELECT entry.entry_sequence sequence,entry.relative_path path,entry.entry_kind kind,entry.exclusion_reason exclusion,
              entry.size_bytes sizeBytes,file.asset_uuid assetUuid,revision.version_label version,revision.checksum checksum
            FROM data_nas_intake_entries entry JOIN data_nas_intake_inventory inventory
              ON inventory.run_handle=entry.run_handle AND inventory.scan_epoch=entry.scan_epoch
            LEFT JOIN data_file_resources file ON file.id=entry.file_id
            LEFT JOIN data_file_revisions revision ON revision.id=file.current_revision_id AND revision.file_id=file.id
            WHERE entry.run_handle=:run AND entry.entry_sequence>:after ORDER BY entry.entry_sequence LIMIT :limit
            """,Map.of("run",run,"after",after,"limit",Math.min(500,Math.max(1,limit))));
    }

    private static long number(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}

    private static MapSqlParameterSource parameters(WorkEntry entry) {
        return new MapSqlParameterSource("run",entry.runHandle()).addValue("epoch",entry.scanEpoch()).addValue("path",entry.pathDigest());
    }

    record WorkEntry(String runHandle,long scanEpoch,String pathDigest,String relativePath,String kind,long sizeBytes,
                     java.time.Instant modifiedAt,String identity,Long fileId,int failures) {
        @Override public String toString(){return "IntakeWork[kind="+kind+",bound="+(fileId!=null)+"]";}
    }

    NasInitializationLease commitPage(NasInitializationRepository.Root root, NasInitializationLease lease, State before, Page page) {
        if(page==null || page.status()==Status.INCOMPLETE || page.failure()!=null || before.checkpoint().pass()==Pass.COMPLETE)
            throw conflict("NAS_INTAKE_PAGE_INCOMPLETE");
        if(!before.checkpoint().rootBinding().equals(page.checkpoint().rootBinding()) || page.entries().size()>500)
            throw conflict("NAS_INTAKE_PAGE_INVALID");
        if(before.checkpoint().pass()==Pass.VERIFY && (!page.entries().isEmpty() || !before.checkpoint().totals().equals(page.checkpoint().totals()))
            || page.checkpoint().pass().ordinal()<before.checkpoint().pass().ordinal()
            || page.checkpoint().pass().ordinal()>before.checkpoint().pass().ordinal()+1
            || (page.status()==Status.COMPLETE)!=(page.checkpoint().pass()==Pass.COMPLETE))
            throw conflict("NAS_INTAKE_PAGE_INVALID");
        byte[] payload=InventoryCheckpointCodec.encode(page.checkpoint());
        int changed=jdbc.update("""
            UPDATE data_nas_intake_inventory SET checkpoint_payload=:payload,checkpoint_digest=:digest,
                inventory_pass=:pass,inventory_digest=:inventoryDigest,page_sequence=page_sequence+1,last_failure_code=NULL,retry_after=NULL
            WHERE run_handle=:run AND scan_epoch=:epoch AND page_sequence=:sequence AND checkpoint_digest=:previous
            """,new MapSqlParameterSource("run",lease.runHandle()).addValue("epoch",before.scanEpoch())
                .addValue("sequence",before.pageSequence()).addValue("previous",hash(InventoryCheckpointCodec.encode(before.checkpoint())))
                .addValue("payload",payload).addValue("digest",hash(payload)).addValue("pass",page.checkpoint().pass().name())
                .addValue("inventoryDigest",page.status()==Status.COMPLETE?page.checkpoint().rollingDigest():null));
        if(changed!=1) throw conflict("NAS_INTAKE_CHECKPOINT_CHANGED");
        long sequence=before.checkpoint().totals().observedEntries();
        for(var entry:page.entries()) {
            if(entry.relativePath()==null || entry.relativePath().length()>2048 || entry.modifiedAt()==null)
                throw conflict("NAS_INTAKE_ENTRY_UNSUPPORTED");
            jdbc.update("""
                INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_sequence,path_digest,relative_path,
                    entry_kind,size_bytes,modified_epoch_second,modified_nano,source_identity,exclusion_reason,publication_state)
                VALUES(:run,:epoch,:sequence,:pathDigest,:path,:kind,:size,:second,:nano,:identity,:reason,:state)
                """,new MapSqlParameterSource("run",lease.runHandle()).addValue("epoch",before.scanEpoch()).addValue("sequence",++sequence)
                    .addValue("pathDigest",NasInitializationApplicationService.digest(entry.relativePath())).addValue("path",entry.relativePath())
                    .addValue("kind",entry.kind().name()).addValue("size",entry.sizeBytes()).addValue("second",entry.modifiedAt().getEpochSecond())
                    .addValue("nano",entry.modifiedAt().getNano()).addValue("identity",entry.identity()).addValue("reason",entry.exclusionReason())
                    .addValue("state",entry.exclusionReason()==null?"PENDING":"EXCLUDED"));
        }
        var totals=page.checkpoint().totals();
        boolean complete=page.status()==Status.COMPLETE;
        var progress=new NasInitializationProgress(totals.observedEntries(),totals.files(),0,0,totals.excluded(),0,0,
            totals.bytes(),0,complete,complete?totals.files():null,complete?totals.bytes():null,null);
        return runs.checkpoint(root,lease,NasInitializationPhase.INVENTORY,progress,"");
    }

    NasInitializationLease restart(NasInitializationRepository.Root root,NasInitializationLease lease,State before,
                                    AdmittedRoot nextRoot,ResumableNasInventoryReader reader) {
        var checkpoint=reader.begin(nextRoot);
        byte[] payload=InventoryCheckpointCodec.encode(checkpoint);
        int changed=jdbc.update("""
            UPDATE data_nas_intake_inventory SET scan_epoch=scan_epoch+1,page_sequence=0,checkpoint_payload=:payload,
              checkpoint_digest=:digest,inventory_pass='ENUMERATE',inventory_digest=NULL,restart_count=restart_count+1,
              last_failure_code='NAS_INTAKE_DIRECTORY_CHANGED',retry_after=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6))
            WHERE run_handle=:run AND scan_epoch=:epoch AND page_sequence=:sequence AND inventory_pass<>'COMPLETE' AND restart_count<3
            """,new MapSqlParameterSource("run",lease.runHandle()).addValue("epoch",before.scanEpoch()).addValue("sequence",before.pageSequence())
                .addValue("payload",payload).addValue("digest",hash(payload)));
        if(changed!=1) throw conflict("NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING");
        // Prior scan entries stay as private history; they are never mixed into the new scan.
        return runs.resetUnfrozenInventory(root,lease);
    }

    NasInitializationLease restartChangedSource(NasInitializationRepository.Root root,NasInitializationLease lease,
        WorkEntry entry,AdmittedRoot admitted,ResumableNasInventoryReader reader) {
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
            || org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw conflict("NAS_INTAKE_TRANSACTION_REQUIRED");
        var run=runs.requireLease(root,lease);
        if(run.phase()!=NasInitializationPhase.OBJECTIFY || entry==null || entry.fileId()==null
            || !lease.runHandle().equals(entry.runHandle()) || !"FILE".equals(entry.kind()) || entry.scanEpoch()<1
            || admitted==null || !root.identity().equals(admitted.rootIdentity())
            || !root.mappingDigest().equals(NasInitializationApplicationService.digest(admitted.root().toString()))
            || !admitted.admissionId().equals(lease.runHandle()+":"+root.latestGeneration()+":"+entry.scanEpoch()))
            throw conflict("NAS_INTAKE_SOURCE_REFRESH_CHANGED");
        var nextRoot=new AdmittedRoot(lease.runHandle()+":"+root.latestGeneration()+":"+Math.addExact(entry.scanEpoch(),1),
            admitted.authority(),admitted.root(),admitted.authorityIdentity(),admitted.rootIdentity(),admitted.storeName(),admitted.storeType());
        byte[] payload=InventoryCheckpointCodec.encode(reader.begin(nextRoot));
        int changed=jdbc.update("""
            UPDATE data_nas_intake_inventory inventory
            JOIN data_nas_intake_entries entry ON entry.run_handle=inventory.run_handle AND entry.scan_epoch=inventory.scan_epoch
                AND entry.path_digest=:path AND entry.file_id=:file AND entry.entry_kind='FILE' AND entry.exclusion_reason IS NULL
                AND entry.publication_state IN ('REGISTERED','WAITING') AND entry.effective_failures=:failures
                AND entry.relative_path=:relative AND entry.size_bytes=:size AND entry.modified_epoch_second=:second
                AND entry.modified_nano=:nano AND entry.source_identity=:identity
            JOIN data_file_resources file ON file.id=entry.file_id AND file.project_id=:project
                AND file.deleted=0 AND file.delete_token=0 AND file.logical_quarantine_record_id IS NULL
            SET inventory.scan_epoch=inventory.scan_epoch+1,inventory.page_sequence=0,inventory.checkpoint_payload=:payload,
                inventory.checkpoint_digest=:digest,inventory.inventory_pass='ENUMERATE',inventory.inventory_digest=NULL,
                inventory.restart_count=inventory.restart_count+1,inventory.last_failure_code='NAS_INTAKE_SOURCE_CHANGED_RESCAN',
                inventory.retry_after=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6))
            WHERE inventory.run_handle=:run AND inventory.scan_epoch=:epoch AND inventory.inventory_pass='COMPLETE'
                AND inventory.restart_count<3 AND inventory.manifest_bucket IS NULL AND inventory.manifest_object_key IS NULL
                AND inventory.manifest_checksum IS NULL AND inventory.manifest_size_bytes IS NULL
            """,parameters(entry).addValue("project",root.projectId()).addValue("file",entry.fileId())
                .addValue("failures",entry.failures()).addValue("relative",entry.relativePath()).addValue("size",entry.sizeBytes())
                .addValue("second",entry.modifiedAt().getEpochSecond()).addValue("nano",entry.modifiedAt().getNano())
                .addValue("identity",entry.identity()).addValue("payload",payload).addValue("digest",hash(payload)));
        if(changed!=1) {
            var exhausted=jdbc.queryForList("""
                SELECT restart_count FROM data_nas_intake_inventory WHERE run_handle=:run AND scan_epoch=:epoch
                    AND inventory_pass='COMPLETE' AND restart_count>=3 FOR SHARE
                """,parameters(entry),Integer.class);
            throw conflict(exhausted.size()==1?"NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING":"NAS_INTAKE_SOURCE_REFRESH_CHANGED");
        }
        // Old entries, file identities and successful objects remain; only a new private scan epoch starts.
        return runs.resetAfterSourceChange(root,lease);
    }
    private static String hash(byte[] bytes) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
    record State(long scanEpoch,long pageSequence,Checkpoint checkpoint) {
        @Override public String toString(){return "InventoryState[epoch="+scanEpoch+",page="+pageSequence+"]";}
    }
}
