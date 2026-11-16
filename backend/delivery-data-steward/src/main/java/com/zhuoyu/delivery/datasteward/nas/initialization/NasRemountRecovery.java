package com.zhuoyu.delivery.datasteward.nas.initialization;

import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationApplicationService.digest;
import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository.conflict;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.InventoryCheckpointCodec;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader;
import com.zhuoyu.delivery.datasteward.nas.metadata.*;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** An old mount checkpoint can prove the original share even if SMB's new physical identifiers differ. */
@Service
public class NasRemountRecovery {
    private final NasInitializationRepository runs;
    private final NasProjectRootScanner scanner;
    private final ProjectMetadataBoundary metadata;
    private final ProjectMetadataIntentRepository intents;
    private final NamedParameterJdbcTemplate db;
    private final AuditLogApplicationService audit;
    private final AuthorizationMutationLockService locks;
    private final SystemRoleApplicationService roles;
    private final TransactionTemplate transaction;

    public NasRemountRecovery(NasInitializationRepository runs, NasProjectRootScanner scanner, ProjectMetadataBoundary metadata,
            ProjectMetadataIntentRepository intents, NamedParameterJdbcTemplate db, AuditLogApplicationService audit,
            AuthorizationMutationLockService locks, SystemRoleApplicationService roles, PlatformTransactionManager manager) {
        this.runs=runs; this.scanner=scanner; this.metadata=metadata; this.intents=intents; this.db=db;
        this.audit=audit; this.locks=locks; this.roles=roles; this.transaction=new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.transaction.setTimeout(15);
    }

    NasInitializationRun recoverIfRemounted(long actor,String projectHandle,String failedRun,long expectedRunVersion) {
        roles.requireSuperAdmin(actor);
        var root=runs.root(projectHandle,false);
        var requestKey=digest("recover-remount:"+failedRun+":"+expectedRunVersion);
        var replay=successor(root,requestKey);
        if(replay!=null) return replay;
        try {
            return attempt(actor,root,failedRun,expectedRunVersion,requestKey);
        } catch (com.zhuoyu.delivery.shared.exception.BusinessException | org.springframework.dao.ConcurrencyFailureException stale) {
            roles.requireSuperAdmin(actor);
            var committed=successor(runs.root(projectHandle,false),requestKey);
            if(committed!=null) return committed;
            throw stale;
        }
    }

    private NasInitializationRun attempt(long actor,NasInitializationRepository.Root root,String failedRun,
            long expectedRunVersion,String requestKey) {
        var projectHandle=root.handle();
        var path=originalPath(root);
        var snapshot=scanner.scan();
        if(snapshot.roots().stream().anyMatch(r -> r.path().equals(path) && root.identity().equals(r.identityDigest()))) return null; // Normal same-mount retry uses its existing lease/state guards.
        var prior=runs.run(root,failedRun);
        if(!prior.canRetry() || prior.rowVersion()!=expectedRunVersion)throw conflict("NAS_REMOUNT_INELIGIBLE");
        if(!path.equals(registeredPath(root,false)))throw conflict("NAS_REMOUNT_MAPPING_CHANGED");
        var proof=anchor(root,failedRun,expectedRunVersion,false);
        var evidence=stableEvidence(scanner,metadata.store(),root.projectId(),root.latestGeneration(),root.identity(),
                path,snapshot,proof,failedRun);

        // Broad discovery is complete before taking locks. Re-read only the selected pinned document before commit.
        return transaction.execute(ignored -> {
            locks.lockSuperAdminMutex();runs.lockProject(root.projectId());
            locks.lockProjectsForSuperAdminMutation(List.of(root.projectId()));
            locks.lockUsersForSuperAdminMutation(List.of(actor));roles.requireSuperAdmin(actor);
            var current=runs.root(projectHandle,true);
            var done=successor(current,requestKey);
            if(done!=null) return done;
            if(!root.equals(current) || !path.equals(registeredPath(current,true)) ||
                    !proof.equals(anchor(current,failedRun,expectedRunVersion,true)))throw conflict("NAS_REMOUNT_STATE_CHANGED");
            var intent=intents.lock(root.projectId(),root.identity());
            if(intent==null || !"VERIFIED".equals(intent.state()) || !proof.sha.equals(intent.sha256())
                || !proof.fileIdentity.equals(intent.fileIdentity()) || !proof.operation.equals(intent.operationId())
                || intent.rowVersion()!=proof.intentVersion || !intent.document().equals(evidence.file.document()))
                throw conflict("NAS_REMOUNT_DOCUMENT_CHANGED");
            var next=evidence.root;
            var params=Map.of("p",root.projectId(),"old",root.identity(),"new",next.rootIdentity(),"rv",root.rowVersion());
            if(db.update("UPDATE data_nas_initialization_roots SET root_identity_digest=:new,row_version=row_version+1 WHERE project_id=:p AND row_version=:rv AND root_identity_digest=:old",params)!=1)
                throw conflict("NAS_REMOUNT_STATE_CHANGED");
            if(db.update("""
                UPDATE data_nas_project_metadata_intents SET root_identity_digest=:next,file_identity=:file,row_version=row_version+1
                WHERE project_id=:p AND root_identity_digest=:old AND row_version=:rv AND state='VERIFIED' AND document_sha256=:sha
                """, Map.of("next",next.rootIdentity(),"file",evidence.file.fileIdentity(),"p",root.projectId(),"old",root.identity(),
                            "rv",proof.intentVersion,"sha",proof.sha))!=1) throw conflict("NAS_REMOUNT_DOCUMENT_CHANGED");
            // Preserve an admitted authority observation so the next remount also has historical store provenance.
            db.update("""
                INSERT INTO data_nas_root_discoveries(candidate_handle,scan_handle,requested_by,authority_identity_digest,
                  root_identity_digest,source_path,source_path_digest,directory_name,expires_at,admitted_project_id)
                VALUES(:candidate,:scan,:actor,:authority,:identity,:path,:pathDigest,:name,
                  TIMESTAMPADD(SECOND,1,CURRENT_TIMESTAMP(6)),:project)
                """, Map.of("candidate","nsc_"+UUID.randomUUID(),"scan","nsd_"+UUID.randomUUID(),"actor",actor,
                    "authority",next.authorityIdentity(),"identity",next.rootIdentity(),"path",path.toString(),
                    "pathDigest",root.mappingDigest(),"name",path.getFileName().toString(),"project",root.projectId()));
            var updated=runs.root(projectHandle,true);
            var started=runs.start(updated,actor,updated.rowVersion(),requestKey,digest(requestKey+":"+next.rootIdentity()),"RECONCILE");
            if(!started.created())throw conflict("NAS_REMOUNT_STATE_CHANGED");
            audit.record(root.projectId(),"data-steward","nas.initialization.remount","NAS_INITIALIZATION_RUN",started.run().runHandle(),actor,
                Map.of("priorRun",failedRun,"priorGeneration",root.latestGeneration(),"generation",started.run().generation(),
                    "priorAuthority",proof.oldAuthority,"currentAuthority",next.authorityIdentity(),"priorRoot",root.identity(),
                    "currentRoot",next.rootIdentity(),"metadataSha256",proof.sha,"priorFileIdentity",proof.fileIdentity,
                    "currentFileIdentity",evidence.file.fileIdentity()));
            var finalRoot=scanner.admitWorkerRoot(path,next.rootIdentity(),next.admissionId());
            try {
                if(!next.equals(finalRoot) || !evidence.file.equals(metadata.store().read(finalRoot,root.projectId(),proof.operation)))
                    throw conflict("NAS_REMOUNT_SOURCE_CHANGED");
            } catch(MetadataFailure failure){throw conflict("NAS_REMOUNT_METADATA_"+failure.reason().name());}
            return started.run();
        });
    }

    private NasInitializationRun successor(NasInitializationRepository.Root root,String key) {
        var ids=db.queryForList("SELECT run_handle FROM data_nas_initialization_runs WHERE project_id=:p AND idempotency_digest=:key AND mode='RECONCILE'",
            Map.of("p",root.projectId(),"key",key),String.class);
        if(ids.size()>1)throw conflict("NAS_REMOUNT_AMBIGUOUS");
        return ids.isEmpty()?null:runs.run(root,ids.getFirst());
    }

    private Path originalPath(NasInitializationRepository.Root root) {
        var paths=db.queryForList("SELECT nas_path FROM data_asset_project_path_mappings WHERE id=:m AND project_id=:p AND enabled=1 AND deleted=0 AND provider_code='NAS'",
            Map.of("m",root.mappingId(),"p",root.projectId()),String.class);
        if(paths.size()!=1 || !digest(paths.getFirst()).equals(root.mappingDigest()))throw conflict("NAS_REMOUNT_MAPPING_CHANGED");
        return Path.of(paths.getFirst());
    }
    private record Mapping(long id,long project,String path,boolean enabled) {}
    private Path registeredPath(NasInitializationRepository.Root root,boolean lock) {
        // The current-read lock also prevents a second NAS mapping appearing in the short commit window.
        var all=db.query("SELECT id,project_id,nas_path,enabled FROM data_asset_project_path_mappings WHERE deleted=0 AND provider_code='NAS'"+
            (lock?" FOR UPDATE":""),Map.of(),(r,i)->new Mapping(r.getLong(1),r.getLong(2),r.getString(3),r.getBoolean(4)));
        var own=all.stream().filter(m->m.id==root.mappingId() && m.project==root.projectId() && m.enabled).findFirst()
            .orElseThrow(()->conflict("NAS_REMOUNT_MAPPING_CHANGED"));
        Path path=Path.of(own.path);
        if(!path.isAbsolute() || !path.normalize().equals(path) || !path.toString().equals(own.path) ||
            !digest(own.path).equals(root.mappingDigest()))throw conflict("NAS_REMOUNT_MAPPING_CHANGED");
        var key=pathKey(path);
        if(all.stream().filter(m->pathKey(Path.of(m.path)).equals(key) || (m.enabled && m.project==root.projectId())).count()!=1)
            throw conflict("NAS_REMOUNT_AMBIGUOUS");
        return path;
    }
    private static String pathKey(Path p) { return Normalizer.normalize(p.normalize().toString(),Normalizer.Form.NFC).toLowerCase(Locale.ROOT); }

    record Anchor(String code,String operation,String sha,long size,String fileIdentity,long intentVersion,
                          String oldAuthority,long epoch,ResumableNasInventoryReader.Checkpoint checkpoint,String checkpointDigest) {}
    private Anchor anchor(NasInitializationRepository.Root root,String failed,long expected,boolean lock) {
        var data=db.query("""
            SELECT p.code,i.operation_id,i.document_sha256,i.size_bytes,i.file_identity,i.row_version,
                   v.scan_epoch,v.checkpoint_payload,v.checkpoint_digest,v.inventory_pass,r.observed_count,r.eligible_count,
                   r.excluded_count,r.observed_bytes
            FROM data_nas_initialization_runs r JOIN data_nas_intake_inventory v ON v.run_handle=r.run_handle
            JOIN data_nas_project_metadata_intents i ON i.project_id=r.project_id AND i.root_identity_digest=r.root_identity_digest
            JOIN core_projects p ON p.id=r.project_id
            WHERE r.run_handle=:run AND r.generation=:generation AND r.project_id=:p AND r.row_version=:rv
              AND r.status='FAILED' AND r.root_identity_digest=:old AND (
                (r.inventory_complete=1 AND v.inventory_pass='COMPLETE') OR
                (r.generation=1 AND r.mode='INITIALIZE' AND r.phase='INVENTORY' AND r.inventory_complete=0 AND v.inventory_pass='ENUMERATE'
                 AND r.objectified_count=0 AND r.verified_count=0 AND r.verified_bytes=0 AND COALESCE(r.transferred_bytes,0)=0
                 AND r.total_file_count IS NULL AND r.total_size_bytes IS NULL AND r.directory_manifest_digest IS NULL
                 AND v.inventory_digest IS NULL AND v.manifest_bucket IS NULL AND v.manifest_object_key IS NULL
                 AND v.manifest_checksum IS NULL AND v.manifest_size_bytes IS NULL))
              AND i.state='VERIFIED' AND i.file_identity IS NOT NULL AND i.size_bytes IS NOT NULL
              AND p.status='ACTIVE' AND p.deleted=0 AND COALESCE(p.asset_status,'ACTIVE')<>'ARCHIVED'
            """,Map.of("run",failed,"generation",root.latestGeneration(),"p",root.projectId(),"rv",expected,"old",root.identity()),(rs,i)-> {
                byte[] bytes=rs.getBytes(8);
                if(!hash(bytes).equals(rs.getString(9)))throw conflict("NAS_INTAKE_CHECKPOINT_CORRUPT");
                var checkpoint=InventoryCheckpointCodec.decode(bytes);
                if(!checkpoint.pass().name().equals(rs.getString("inventory_pass")))throw conflict("NAS_INTAKE_CHECKPOINT_CORRUPT");
                if(checkpoint.pass()==ResumableNasInventoryReader.Pass.ENUMERATE){
                    var t=checkpoint.totals();
                    if(root.publishedGeneration()!=0 || t.observedEntries()!=rs.getLong("observed_count") || t.files()!=rs.getLong("eligible_count")
                        || t.excluded()!=rs.getLong("excluded_count") || t.bytes()!=rs.getLong("observed_bytes"))throw conflict("NAS_REMOUNT_PARTIAL_LEDGER_CHANGED");
                }
                return new Anchor(rs.getString(1),rs.getString(2),rs.getString(3),rs.getLong(4),rs.getString(5),rs.getLong(6),null,rs.getLong(7),checkpoint,rs.getString("checkpoint_digest"));
            });
        var authorities=db.queryForList("""
            SELECT DISTINCT authority_identity_digest FROM data_nas_root_discoveries
            WHERE admitted_project_id=:p AND root_identity_digest=:old AND source_path_digest=:path
            """,Map.of("p",root.projectId(),"old",root.identity(),"path",root.mappingDigest()),String.class);
        if(data.size()!=1 || authorities.size()!=1)throw conflict("NAS_REMOUNT_PRIOR_PROOF_UNAVAILABLE");
        var a=data.getFirst();
        if(a.checkpoint.pass()==ResumableNasInventoryReader.Pass.ENUMERATE)requireUnpublished(root.projectId(),failed,a.epoch,a.checkpoint.totals(),lock);
        return new Anchor(a.code,a.operation,a.sha,a.size,a.fileIdentity,a.intentVersion,authorities.getFirst(),a.epoch,a.checkpoint,a.checkpointDigest);
    }
    private void requireUnpublished(long project,String run,long epoch,ResumableNasInventoryReader.Totals totals,boolean lock) {
        var params=Map.of("p",project,"r",run,"e",epoch);
        // Lock indexed project ranges on the commit pass. Include soft-deleted evidence.
        for(String table:List.of("data_file_resources","data_file_source_bindings","data_file_revisions","data_file_revision_objects",
                "data_file_content_evidence","data_objectification_job_items","data_object_migration_tasks")){
            if(!db.queryForList("SELECT project_id FROM "+table+" WHERE project_id=:p LIMIT 1"+(lock?" FOR UPDATE":""),params).isEmpty())
                throw conflict("NAS_REMOUNT_PARTIAL_ALREADY_PUBLISHED");
        }
        if(!db.queryForList("""
            SELECT run_handle FROM data_nas_initialization_runs WHERE project_id=:p AND (run_handle<>:r OR active_project_id IS NOT NULL) LIMIT 1
            """+(lock?" FOR UPDATE":""),params).isEmpty()) throw conflict("NAS_REMOUNT_PARTIAL_ALREADY_PUBLISHED");
        if(!db.queryForList("""
            SELECT run_handle FROM data_nas_intake_entries WHERE run_handle=:r AND
               (file_id IS NOT NULL OR publication_state NOT IN ('PENDING','EXCLUDED')
                 OR (publication_state='EXCLUDED')<>(exclusion_reason IS NOT NULL)) LIMIT 1
            """+(lock?" FOR UPDATE":""),params).isEmpty())throw conflict("NAS_REMOUNT_PARTIAL_ALREADY_PUBLISHED");
        var counts=db.queryForMap("""
            SELECT COUNT(*) AS observations,
              COALESCE(SUM(CASE WHEN entry_kind='FILE' AND exclusion_reason IS NULL THEN 1 ELSE 0 END),0) AS files,
              COALESCE(SUM(CASE WHEN entry_kind='DIRECTORY' AND exclusion_reason IS NULL THEN 1 ELSE 0 END),0) AS dirs,
              COALESCE(SUM(CASE WHEN exclusion_reason IS NOT NULL THEN 1 ELSE 0 END),0) AS exclusions,
              COALESCE(SUM(CASE WHEN entry_kind='FILE' AND exclusion_reason IS NULL THEN size_bytes ELSE 0 END),0) AS bytes
            FROM data_nas_intake_entries WHERE run_handle=:r AND scan_epoch=:e
            """,params);
        if(number(counts,"observations")!=totals.observedEntries() || number(counts,"files")!=totals.files()
            || number(counts,"dirs")!=totals.directories() || number(counts,"exclusions")!=totals.excluded()
            || number(counts,"bytes")!=totals.bytes())throw conflict("NAS_REMOUNT_PARTIAL_LEDGER_CHANGED");
    }
    private static long number(Map<String,Object> counts,String key){return ((Number)counts.get(key)).longValue();}
    static String hash(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }

    static NasProjectRootScanner.ObservedRoot exactRoot(NasProjectRootScanner.Snapshot snapshot,Path path) {
        var matches=snapshot.roots().stream().filter(r->pathKey(r.path()).equals(pathKey(path))).toList();
        if(matches.size()!=1 || !matches.getFirst().path().equals(path) || matches.getFirst().identityDigest()==null)
            throw conflict("NAS_REMOUNT_MAPPING_CHANGED");
        return matches.getFirst();
    }
    record Evidence(AdmittedRoot root,ProjectMetadataFileStore.ReadResult file) {}
    static Evidence stableEvidence(NasProjectRootScanner scanner,ProjectMetadataFileStore store,long project,long generation,String oldIdentity,
            Path path,NasProjectRootScanner.Snapshot snapshot,Anchor proof,String failed) {
        var first=observe(scanner,store,project,generation,oldIdentity,path,snapshot,proof,failed);
        var repeated=scanner.scan();
        if(!snapshot.equals(repeated))throw conflict("NAS_REMOUNT_SOURCE_CHANGED");
        var last=observe(scanner,store,project,generation,oldIdentity,path,repeated,proof,failed);
        if(!first.equals(last))throw conflict("NAS_REMOUNT_SOURCE_CHANGED");
        return last;
    }
    private static Evidence observe(NasProjectRootScanner scanner,ProjectMetadataFileStore store,long project,long generation,String oldIdentity,
            Path path,NasProjectRootScanner.Snapshot snapshot,Anchor anchor,String failed) {
        var target=exactRoot(snapshot,path);
        var next=scanner.admitWorkerRoot(path,target.identityDigest(),failed+":"+generation+":"+anchor.epoch);
        if(!next.authorityIdentity().equals(snapshot.authorityIdentityDigest()) || next.authorityIdentity().equals(anchor.oldAuthority))
            throw conflict("NAS_REMOUNT_AUTHORITY_UNCHANGED");
        var original=new AdmittedRoot(next.admissionId(),next.authority(),path,anchor.oldAuthority,oldIdentity,next.storeName(),next.storeType());
        try {ResumableNasInventoryReader.verifyHistorical(original,anchor.checkpoint);}
        catch(IllegalArgumentException | ArithmeticException invalid){throw conflict("NAS_REMOUNT_INVALID_PRIOR_CHECKPOINT");}
        try {
            var file=store.read(next,project,anchor.operation);
            if(file.document().projectId()!=project || !anchor.code.equals(file.document().projectCode()) ||
               !anchor.sha.equals(file.sha256()) || anchor.size!=file.sizeBytes())throw conflict("NAS_REMOUNT_DOCUMENT_CHANGED");
            for(var sibling:snapshot.roots()) {
                if(sibling.path().equals(path))continue;
                var other=scanner.admitWorkerRoot(sibling.path(),sibling.identityDigest(),next.admissionId());
                if(!other.authorityIdentity().equals(next.authorityIdentity()))throw conflict("NAS_REMOUNT_SOURCE_CHANGED");
                try {store.read(other,project,anchor.operation);}
                catch(MetadataFailure missing) {
                    if(missing.reason()==MetadataFailure.Reason.METADATA_NOT_FOUND || missing.reason()==MetadataFailure.Reason.EXISTING_CONTENT_CONFLICT)continue;
                    throw missing;
                }
                throw conflict("NAS_REMOUNT_AMBIGUOUS");
            }
            return new Evidence(next,file);
        } catch(MetadataFailure failure){throw conflict("NAS_REMOUNT_METADATA_"+failure.reason().name());}
    }
}
