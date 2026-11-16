package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.*;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import com.zhuoyu.delivery.datasteward.nas.metadata.*;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.security.MessageDigest;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class NasRemountRecoveryTest {
    static final String OLD="nsr_11111111-1111-4111-8111-111111111111",HANDLE="nsp_22222222-2222-4222-8222-222222222222";
    static final Path AUTH=Path.of("/private/isolated-share"),TARGET=AUTH.resolve("101-测试项目"),PEER=AUTH.resolve("另一目录");
    static final Instant AT=Instant.parse("2026-01-02T09:30:00Z");
    static final String CODE="101-TEST",OP="test-original-create-operation";
    JdbcTemplate db; NasRemountRecovery service; NasProjectRootScanner scanner; ObjectMapper json=new ObjectMapper();
    ProjectMetadataDocument document=new ProjectMetadataDocument(1,842,CODE,"测试项目",null,null,"CNY",null,null,null,null,1,AT);
    final TestFs fs=new TestFs(); int writes=0; boolean peerCopy=false,invalidContent=false,unsafeMeta=false,driftAtCommit=false; int targetReads=0;
    final AuditLogApplicationService audit=mock(AuditLogApplicationService.class);
    String oldRoot,oldAuthority;
    static String hash(byte[] bytes) {try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new RuntimeException(e);}}
    static class TestFs implements NasRootFileSystem {
        boolean remounted=false,replacedOnly=false,wrongStore=false,symlink=false;
        public Path canonical(Path p){return p;}
        public Store store(Path p){return new Store(wrongStore?"//other-host/share":"//trusted-host/share","smbfs");}
        public Metadata stat(Path p){return new Metadata(true,symlink&&p.equals(TARGET),
            (remounted || (replacedOnly && p.equals(TARGET))?"new-":"old-")+p.getFileName(),AT);}
        public List<Path> children(Path p){return List.of(TARGET,PEER);}
    }
    @BeforeEach void create() throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db=new JdbcTemplate(ds);
        db.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,code VARCHAR,status VARCHAR,deleted INT,asset_status VARCHAR)");
        db.execute("CREATE TABLE data_asset_project_path_mappings(id BIGINT PRIMARY KEY,project_id BIGINT,provider_code VARCHAR,nas_path VARCHAR,enabled INT,deleted INT)");
        db.execute("CREATE TABLE data_nas_initialization_roots(project_id BIGINT PRIMARY KEY, project_handle VARCHAR UNIQUE, mapping_id BIGINT,mapping_path_digest VARCHAR,root_identity_digest VARCHAR UNIQUE,rule_version VARCHAR,latest_generation BIGINT,published_generation BIGINT,row_version BIGINT)");
        db.execute("""
          CREATE TABLE data_nas_initialization_runs(run_handle VARCHAR PRIMARY KEY,project_id BIGINT,generation BIGINT,mode VARCHAR,
            status VARCHAR DEFAULT 'QUEUED',phase VARCHAR DEFAULT 'DISCOVER',root_identity_digest VARCHAR,rule_version VARCHAR,
            idempotency_digest VARCHAR,request_digest VARCHAR,requested_by BIGINT,observed_count BIGINT DEFAULT 0,eligible_count BIGINT DEFAULT 0,
            objectified_count BIGINT DEFAULT 0,verified_count BIGINT DEFAULT 0,excluded_count BIGINT DEFAULT 0,waiting_count BIGINT DEFAULT 0,
            problem_count BIGINT DEFAULT 0,observed_bytes BIGINT DEFAULT 0,verified_bytes BIGINT DEFAULT 0,inventory_complete INT DEFAULT 0,
            total_file_count BIGINT,total_size_bytes BIGINT,transferred_bytes BIGINT,row_version BIGINT DEFAULT 0,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
            active_project_id BIGINT AS (CASE WHEN status IN ('QUEUED','RUNNING','PAUSING','PAUSED') THEN project_id ELSE NULL END),
            UNIQUE(project_id,generation),UNIQUE(active_project_id))
          """);
        db.execute("CREATE TABLE data_nas_intake_inventory(run_handle VARCHAR PRIMARY KEY,scan_epoch BIGINT,inventory_pass VARCHAR,checkpoint_payload VARBINARY,checkpoint_digest VARCHAR,last_failure_code VARCHAR)");
        db.execute("CREATE TABLE data_nas_intake_entries(run_handle VARCHAR,scan_epoch BIGINT,entry_kind VARCHAR,exclusion_reason VARCHAR,publication_state VARCHAR)");
        db.execute("CREATE TABLE data_nas_initialization_events(run_handle VARCHAR,run_row_version BIGINT,event_type VARCHAR,actor_id BIGINT,details_json VARCHAR)");
        db.execute("CREATE TABLE data_nas_root_discoveries(candidate_handle VARCHAR,scan_handle VARCHAR,requested_by BIGINT,authority_identity_digest VARCHAR,root_identity_digest VARCHAR,source_path VARCHAR,source_path_digest VARCHAR,directory_name VARCHAR,expires_at TIMESTAMP,admitted_project_id BIGINT)");
        db.execute("CREATE TABLE data_nas_project_metadata_intents(project_id BIGINT PRIMARY KEY,operation_id VARCHAR,root_identity_digest VARCHAR,creation_kind VARCHAR,document_payload VARBINARY,document_sha256 VARCHAR,document_version BIGINT,document_updated_at TIMESTAMP,size_bytes BIGINT,file_identity VARCHAR,row_version BIGINT,state VARCHAR)");
        db.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,asset_uuid UUID UNIQUE)");
        db.execute("CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,file_id BIGINT UNIQUE,asset_uuid UUID)");
        db.execute("CREATE TABLE data_file_revision_objects(id BIGINT PRIMARY KEY,revision_id BIGINT,object_version_id BIGINT,current_read INT)");
        db.execute("CREATE TABLE data_file_object_versions(id BIGINT PRIMARY KEY,file_id BIGINT,storage_object_id BIGINT)");
        db.execute("CREATE TABLE data_storage_objects(id BIGINT PRIMARY KEY,object_key VARCHAR)");
        db.execute("INSERT INTO data_file_resources SELECT X,RANDOM_UUID() FROM SYSTEM_RANGE(1,841)");
        db.execute("INSERT INTO data_file_source_bindings SELECT id+1000,id,asset_uuid FROM data_file_resources");
        db.execute("INSERT INTO data_file_revision_objects SELECT id+2000,id+3000,id+4000,1 FROM data_file_resources");
        db.execute("INSERT INTO data_file_object_versions SELECT id+4000,id,id+5000 FROM data_file_resources");
        db.execute("INSERT INTO data_storage_objects SELECT id+5000,CONCAT('object-key-',id) FROM data_file_resources");
        db.update("INSERT INTO core_projects VALUES(842,?,'ACTIVE',0,'ACTIVE')",CODE);
        db.update("INSERT INTO data_asset_project_path_mappings VALUES(9,842,'NAS',?,1,0)",TARGET.toString());
        scanner=new NasProjectRootScanner(fs,true,AUTH.toString(),"//trusted-host/share","smbfs",3000,new com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate(com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate.Mode.OPEN));
        oldAuthority=scanner.scan().authorityIdentityDigest();oldRoot=scanner.scan().roots().stream().filter(r->r.path().equals(TARGET)).findFirst().orElseThrow().identityDigest();
        var md=NasInitializationApplicationService.digest(TARGET.toString());
        db.update("INSERT INTO data_nas_initialization_roots VALUES(842,?,9,?,?,'nas-authority-v1',1,0,3)",HANDLE,md,oldRoot);
        db.update("INSERT INTO data_nas_root_discoveries(authority_identity_digest,root_identity_digest,source_path,source_path_digest,admitted_project_id) VALUES(?,?,?,?,842)",oldAuthority,oldRoot,TARGET.toString(),md);
        db.update("INSERT INTO data_nas_initialization_runs(run_handle,project_id,generation,mode,status,phase,root_identity_digest,row_version,verified_count,objectified_count,inventory_complete) VALUES(?,842,1,'INITIALIZE','FAILED','OBJECTIFY',?,8231,841,841,1)",OLD,oldRoot);
        db.update("INSERT INTO data_nas_intake_entries VALUES(?,2,'FILE',NULL,'REGISTERED')",OLD);
        var codec=new ProjectMetadataCodec(json);var bs=codec.encode(document);
        db.update("INSERT INTO data_nas_project_metadata_intents VALUES(842,?,?,'EXISTING_FOLDER',?,?,1,?,?, '10:23',7,'VERIFIED')",OP,oldRoot,bs,hash(bs),java.sql.Timestamp.from(AT),bs.length);
        var readPort=(ProjectMetadataIoPort)(admitted,operation,projectId,content,op)->{
            if(operation!=ProjectMetadataIoPort.Operation.READ){writes++;throw new AssertionError("NAS source write");}
            if(admitted.root().equals(PEER)&&!peerCopy)throw new MetadataFailure(MetadataFailure.Reason.METADATA_NOT_FOUND);
            if(unsafeMeta)throw new MetadataFailure(MetadataFailure.Reason.UNSAFE_EXISTING_FILE);
            if(admitted.root().equals(TARGET))targetReads++;
            var current=(invalidContent || driftAtCommit && targetReads>=3)?codec.encode(new ProjectMetadataDocument(1,842,CODE,"被替换的文本",null,null,"CNY",null,null,null,null,1,AT)):codec.encode(document);
            return new ProjectMetadataIoPort.Result(ProjectMetadataIoPort.Status.READ,current,hash(current),current.length,"45:23");
        };
        var meta=mock(ProjectMetadataBoundary.class);when(meta.store()).thenReturn(new ProjectMetadataFileStore(codec,readPort));
        var old=scanner.admitWorkerRoot(TARGET,oldRoot,OLD+":1:2");
        var r=new ResumableNasInventoryReader(mock(PinnedDirectoryPort.class),ResumableNasInventoryReader.Limits.defaults());
        var begin=r.begin(old);var complete=new ResumableNasInventoryReader.Checkpoint(begin.rootBinding(),ResumableNasInventoryReader.Pass.COMPLETE,List.of(),"a".repeat(64),"a".repeat(64),new ResumableNasInventoryReader.Totals(842,842,1,0,843));
        byte[] checkpoint=InventoryCheckpointCodec.encode(complete);
        db.update("INSERT INTO data_nas_intake_inventory VALUES(?,2,'COMPLETE',?,?,'STORAGE_CONTENT_VERIFICATION_UNAVAILABLE')",OLD,checkpoint,hash(checkpoint));
        db.execute("ALTER TABLE data_nas_initialization_runs ADD directory_manifest_digest VARCHAR");
        for(String name:List.of("inventory_digest","manifest_bucket","manifest_object_key","manifest_checksum","manifest_size_bytes"))
            db.execute("ALTER TABLE data_nas_intake_inventory ADD "+name+" VARCHAR");
        db.execute("ALTER TABLE data_nas_intake_entries ADD file_id BIGINT");
        db.execute("ALTER TABLE data_nas_intake_entries ADD size_bytes BIGINT DEFAULT 0");
        for(String table:List.of("data_file_resources","data_file_source_bindings","data_file_revision_objects"))
            db.execute("ALTER TABLE "+table+" ADD project_id BIGINT DEFAULT 842");
        for(String table:List.of("data_file_revisions","data_file_content_evidence","data_objectification_job_items","data_object_migration_tasks"))
            db.execute("CREATE TABLE "+table+" (project_id BIGINT)");
        var named=new NamedParameterJdbcTemplate(db);var locks=mock(AuthorizationMutationLockService.class);
        doAnswer(call->{ db.queryForList("SELECT id FROM core_projects WHERE id=842 FOR UPDATE");return null; }).when(locks).lockSuperAdminMutex();
        var roles=mock(SystemRoleApplicationService.class);
        service=new NasRemountRecovery(new NasInitializationRepository(named),scanner,meta,new ProjectMetadataIntentRepository(named,json),named,audit,locks,roles,new DataSourceTransactionManager(ds));
    }
    @AfterEach void stop(){scanner.close();assertThat(writes).isZero();}
    private String businessIdentity() {
        var digest=db.query("""
            SELECT f.id,f.asset_uuid,b.id,b.asset_uuid,o.id,o.revision_id,o.object_version_id,o.current_read,
              v.id,s.id,s.object_key FROM data_file_resources f JOIN data_file_source_bindings b ON b.file_id=f.id
              JOIN data_file_object_versions v ON v.file_id=f.id JOIN data_file_revision_objects o ON o.object_version_id=v.id
              JOIN data_storage_objects s ON s.id=v.storage_object_id ORDER BY f.id
            """,(rs,n)->java.util.stream.IntStream.rangeClosed(1,11).mapToObj(i->{try{return rs.getString(i);}catch(Exception e){throw new RuntimeException(e);}}).toList().toString());
        assertThat(digest).hasSize(841);return hash(digest.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun recover(){return service.recoverIfRemounted(83,HANDLE,OLD,8231);}
    private void untouched(){assertThat(db.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs",Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT root_identity_digest FROM data_nas_initialization_roots",String.class)).isEqualTo(oldRoot);}
    @Test void sameMountUsesOrdinaryRetry(){assertThat(recover()).isNull();untouched();}
    @Test void remountQueuesFreshGenerationAndPreserves841CompleteObjectIdentities() {
        String preserved=businessIdentity();fs.remounted=true;var result=recover();var again=recover();
        assertThat(result.runHandle()).isEqualTo(again.runHandle());assertThat(result.generation()).isEqualTo(2);
        assertThat(result.phase().name()).isEqualTo("DISCOVER");assertThat(result.status().name()).isEqualTo("QUEUED");
        assertThat(result.mode()).isEqualTo("RECONCILE");assertThat(businessIdentity()).isEqualTo(preserved);
        assertThat(db.queryForMap("SELECT verified_count,status,root_identity_digest FROM data_nas_initialization_runs WHERE generation=1").values()).containsExactly(841L,"FAILED",oldRoot);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM data_nas_intake_inventory",Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events",Integer.class)).isEqualTo(1);
        verify(audit,times(1)).record(eq(842L),eq("data-steward"),eq("nas.initialization.remount"),anyString(),eq(result.runHandle()),eq(83L),anyMap());
    }
    @Test void refusesWrongStoreOrDifferentHistoricalStoreBinding(){fs.remounted=true;fs.wrongStore=true;
        assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();
        fs.wrongStore=false;db.update("UPDATE data_nas_root_discoveries SET authority_identity_digest=?", "c".repeat(64));
        assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();}
    @Test void refusesReplacedRootOnSameMountOrReplacedMetadata(){fs.replacedOnly=true;
        assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();
        fs.remounted=true;invalidContent=true;assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();}
    @Test void refusesDuplicateDocumentAndDuplicateMapping(){fs.remounted=true;peerCopy=true;
        assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();peerCopy=false;
        db.update("INSERT INTO data_asset_project_path_mappings VALUES(10,999,'NAS',?,1,0)",TARGET.toString());
        assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();}
    @Test void refusesSymlinkAndUnsafeMetadata(){fs.remounted=true;fs.symlink=true;assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();
        fs.symlink=false;unsafeMeta=true;assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();}
    @Test void documentChangedWhileWaitingForCommitRollsBackEvenAfterStartingRun(){
        fs.remounted=true;driftAtCommit=true;
        assertThatThrownBy(this::recover).isInstanceOf(BusinessException.class);untouched();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events",Integer.class)).isZero();
    }
    @Test void rollbackOnAuditFailure(){fs.remounted=true;doThrow(new IllegalStateException("audit")).when(audit).record(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyMap());
        assertThatThrownBy(this::recover).hasMessage("audit");untouched();}
    @Test void concurrentRetryProducesOneGeneration() throws Exception {fs.remounted=true;var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)){
            var a=executor.submit(()->{start.await();return recover().runHandle();});var b=executor.submit(()->{start.await();return recover().runHandle();});
            start.countDown();assertThat(a.get(15,TimeUnit.SECONDS)).isEqualTo(b.get(15,TimeUnit.SECONDS));}
        assertThat(db.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs",Integer.class)).isEqualTo(2);}
    private ResumableNasInventoryReader.Checkpoint partial() throws Exception {
        fs.remounted=true;
        document=new ProjectMetadataDocument(1,843,"114-HK","香港测试",null,null,"CNY",null,null,null,null,1,AT);
        var payload=new ProjectMetadataCodec(json).encode(document);
        db.update("UPDATE core_projects SET id=843,code='114-HK'");
        db.update("UPDATE data_nas_initialization_roots SET project_id=843");
        db.update("UPDATE data_nas_root_discoveries SET admitted_project_id=843");
        db.update("UPDATE data_asset_project_path_mappings SET project_id=843");
        db.update("UPDATE data_nas_project_metadata_intents SET project_id=843,document_payload=?,document_sha256=?,size_bytes=?",payload,hash(payload),payload.length);
        db.update("UPDATE data_nas_initialization_runs SET project_id=843, inventory_complete=0,phase='INVENTORY',row_version=47,verified_count=0,objectified_count=0,observed_count=200,eligible_count=189,excluded_count=2,observed_bytes=189");
        db.update("DELETE FROM data_nas_intake_entries");
        for(int epoch:List.of(1,2)){
            int files=epoch==2?189:1197;
            db.update("INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_kind,publication_state,size_bytes) SELECT ?,?,'FILE','PENDING',1 FROM SYSTEM_RANGE(1,?)",OLD,epoch,files);
            db.update("INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_kind,exclusion_reason,publication_state,size_bytes) SELECT ?,?,'FILE','SYSTEM','EXCLUDED',50 FROM SYSTEM_RANGE(1,2)",OLD,epoch);
        }
        db.update("INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_kind,publication_state,size_bytes) SELECT ?,2,'DIRECTORY','PENDING',0 FROM SYSTEM_RANGE(1,9)",OLD);
        var sourceCp=InventoryCheckpointCodec.decode(db.queryForObject("SELECT checkpoint_payload FROM data_nas_intake_inventory",byte[].class));
        var frame=new ResumableNasInventoryReader.Frame("",new PinnedDirectoryPort.DirectoryStamp("d".repeat(64),AT),"e".repeat(64),500,200,"香港最后一个文件.txt");
        var cp=new ResumableNasInventoryReader.Checkpoint(sourceCp.rootBinding(),ResumableNasInventoryReader.Pass.ENUMERATE,List.of(frame),"f".repeat(64),null,new ResumableNasInventoryReader.Totals(189,189,9,2,200));
        byte[] bytes=InventoryCheckpointCodec.encode(cp);
        db.update("UPDATE data_nas_intake_inventory SET checkpoint_payload=?,checkpoint_digest=?,inventory_pass='ENUMERATE'",bytes,hash(bytes));
        return cp;
    }
    private com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun retry843(){return service.recoverIfRemounted(83,HANDLE,OLD,47);}
    @Test void partialLeavesOldEpochsAndStartsEmptyGeneration() throws Exception {
        var cp=partial();var oldBytes=InventoryCheckpointCodec.encode(cp);var result=retry843();
        assertThat(result.generation()).isEqualTo(2);assertThat(result.phase().name()).isEqualTo("DISCOVER");
        assertThat(result.progress().observed()).isZero();
        assertThat(db.queryForObject("SELECT checkpoint_payload FROM data_nas_intake_inventory WHERE run_handle=?",byte[].class,OLD)).isEqualTo(oldBytes);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM data_nas_intake_entries WHERE run_handle=?",Integer.class,result.runHandle())).isZero();
        assertThat(retry843().runHandle()).isEqualTo(result.runHandle());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=843",Integer.class)).isZero();
    }
    @Test void partialRejectsPreviouslyPublishedAssetEvenWhenCountersAreZero() throws Exception {
        partial();db.update("INSERT INTO data_objectification_job_items VALUES(843)");
        assertThatThrownBy(this::retry843).isInstanceOf(BusinessException.class);untouched();
        db.update("DELETE FROM data_objectification_job_items");db.update("UPDATE data_nas_intake_entries SET file_id=120 WHERE scan_epoch=1");
        assertThatThrownBy(this::retry843).isInstanceOf(BusinessException.class);untouched();
    }
    @Test void partialRejectsMixedInventoryAndActiveTask() throws Exception {
        partial();db.update("UPDATE data_nas_initialization_roots SET published_generation=1");
        assertThatThrownBy(this::retry843).isInstanceOf(BusinessException.class);untouched();
        db.update("UPDATE data_nas_initialization_roots SET published_generation=0");
        db.update("INSERT INTO data_nas_initialization_runs(run_handle,project_id,generation,status) VALUES('other',843,4,'RUNNING')");
        assertThatThrownBy(this::retry843).isInstanceOf(BusinessException.class);
        assertThat(db.queryForObject("SELECT root_identity_digest FROM data_nas_initialization_roots",String.class)).isEqualTo(oldRoot);
    }
    @Test void partialRejectsCounterOrCursorDriftEvenWithMatchingPayloadSha() throws Exception {
        var cp=partial();db.update("UPDATE data_nas_initialization_runs SET eligible_count=188");
        assertThatThrownBy(this::retry843).isInstanceOf(BusinessException.class);untouched();
        db.update("UPDATE data_nas_initialization_runs SET eligible_count=189");
        var invalid=new ResumableNasInventoryReader.Checkpoint(cp.rootBinding(),cp.pass(),List.of(),cp.rollingDigest(),null,cp.totals());
        var bytes=InventoryCheckpointCodec.encode(invalid);db.update("UPDATE data_nas_intake_inventory SET checkpoint_payload=?,checkpoint_digest=?",bytes,hash(bytes));
        assertThatThrownBy(this::retry843).isInstanceOf(BusinessException.class);untouched();
    }
    @Test void realPinnedReadsAndFreshTwoPassInventoryAfterDirectoryMountSwap(@org.junit.jupiter.api.io.TempDir Path temporary) throws Exception {
        nativeAfterSwap(temporary,false);
    }
    @Test void lostPartialCursorIsNeverReusedAfterRealIsolatedRemount(@org.junit.jupiter.api.io.TempDir Path temporary) throws Exception {
        nativeAfterSwap(temporary,true);
    }
    private void nativeAfterSwap(Path temporary,boolean interrupted) throws Exception {
        if(interrupted)partial();
        long id=document.projectId();

        var tmp=temporary.toRealPath();var authority=java.nio.file.Files.createDirectory(tmp.resolve("share"));
        var project=java.nio.file.Files.createDirectory(authority.resolve("demo"));
        var codec=new ProjectMetadataCodec(json);var payload=codec.encode(document);
        java.nio.file.Files.write(project.resolve(ProjectMetadataDocument.FILE_NAME),payload);
        var fsLocal=new NioNasRootFileSystem();var store=fsLocal.store(authority);
        var gate=new com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate(com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate.Mode.OPEN);
        Path nativeDir=Path.of("").toAbsolutePath();
        while(nativeDir!=null && !java.nio.file.Files.isDirectory(nativeDir.resolve("scripts/ops/native"))) nativeDir=nativeDir.getParent();
        if(nativeDir==null) throw new IllegalStateException("Missing repository NAS test helpers");
        nativeDir=nativeDir.resolve("scripts/ops/native");
        Path python=Path.of(System.getProperty("metadata.test.python", "/usr/bin/python3")).toRealPath();
        Path mf=nativeDir.resolve("nas-project-metadata.py"), inv=nativeDir.resolve("nas-project-inventory.py");
        String pyDigest=hash(java.nio.file.Files.readAllBytes(python));
        var fileStore=new ProjectMetadataFileStore(codec,new PythonProjectMetadataIoPort(json,mf,hash(java.nio.file.Files.readAllBytes(mf)),
            python,pyDigest,java.time.Duration.ofSeconds(5),gate));
        var inventory=new ResumableNasInventoryReader(new PythonPinnedDirectoryPort(json,inv,hash(java.nio.file.Files.readAllBytes(inv)),python,pyDigest,
                java.time.Duration.ofSeconds(5),gate),ResumableNasInventoryReader.Limits.defaults());
        try(var realScanner=new NasProjectRootScanner(fsLocal,true,authority.toString(),store.name(),store.type(),3000,gate)){
            if(interrupted)for(int k=1;k<=400;k++)java.nio.file.Files.writeString(project.resolve("old-"+k+".txt"),"old");
            var before=realScanner.scan();var old=realScanner.admitWorkerRoot(project,before.roots().getFirst().identityDigest(),OLD+":1:2");
            var fixed=fileStore.read(old,id,OP);var begin=inventory.begin(old);
            var checkpoint=new ResumableNasInventoryReader.Checkpoint(begin.rootBinding(),ResumableNasInventoryReader.Pass.COMPLETE,List.of(),
                "a".repeat(64),"a".repeat(64),new ResumableNasInventoryReader.Totals(842,842,0,0,842));
            if(interrupted){
                var actual=inventory.next(old,begin,200,()->false);
                assertThat(actual.status()).isEqualTo(ResumableNasInventoryReader.Status.MORE);
                checkpoint=actual.checkpoint();assertThat(checkpoint.pass()).isEqualTo(ResumableNasInventoryReader.Pass.ENUMERATE);
                db.update("DELETE FROM data_nas_intake_entries WHERE scan_epoch=2");
                for(var entry:actual.entries())db.update("INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_kind,exclusion_reason,publication_state,size_bytes) VALUES(?,2,?,?,?,?)",
                    OLD,entry.kind().name(),entry.exclusionReason(),entry.exclusionReason()==null?"PENDING":"EXCLUDED",entry.sizeBytes());
                var t=checkpoint.totals();
                db.update("UPDATE data_nas_initialization_runs SET observed_count=?,eligible_count=?,excluded_count=?,observed_bytes=?",t.observedEntries(),t.files(),t.excluded(),t.bytes());
            }
            byte[] cp=InventoryCheckpointCodec.encode(checkpoint);String pd=NasInitializationApplicationService.digest(project.toString());
            db.update("UPDATE data_asset_project_path_mappings SET nas_path=?",project.toString());
            db.update("UPDATE data_nas_initialization_roots SET mapping_path_digest=?,root_identity_digest=?",pd,old.rootIdentity());
            db.update("UPDATE data_nas_initialization_runs SET root_identity_digest=?",old.rootIdentity());
            db.update("UPDATE data_nas_intake_inventory SET checkpoint_payload=?,checkpoint_digest=?",cp,hash(cp));
            db.update("UPDATE data_nas_project_metadata_intents SET root_identity_digest=?,file_identity=?",old.rootIdentity(),fixed.fileIdentity());
            db.update("UPDATE data_nas_root_discoveries SET root_identity_digest=?,authority_identity_digest=?,source_path=?,source_path_digest=?",
                old.rootIdentity(),old.authorityIdentity(),project.toString(),pd);
            java.nio.file.Files.move(authority,tmp.resolve("previous-share"));
            java.nio.file.Files.createDirectories(project);
            Path props=project.resolve(ProjectMetadataDocument.FILE_NAME);
            java.nio.file.Files.write(props,payload);
            for(int k=1;k<=842;k++)java.nio.file.Files.writeString(project.resolve("document-"+k+".txt"),"fixture "+k);
            var beforeAttributes=java.nio.file.Files.readAttributes(props,java.nio.file.attribute.BasicFileAttributes.class);
            var meta=mock(ProjectMetadataBoundary.class);when(meta.store()).thenReturn(fileStore);
            var named=new NamedParameterJdbcTemplate(db);
            var svc=new NasRemountRecovery(new NasInitializationRepository(named),realScanner,meta,new ProjectMetadataIntentRepository(named,json),
                    named,audit,mock(AuthorizationMutationLockService.class),mock(SystemRoleApplicationService.class),new DataSourceTransactionManager(db.getDataSource()));
            var priorIdentity=businessIdentity();var next=svc.recoverIfRemounted(83,HANDLE,OLD,interrupted?47:8231);
            assertThat(next.generation()).isEqualTo(2);
            var root=realScanner.admitWorkerRoot(project,realScanner.scan().roots().getFirst().identityDigest(),next.runHandle()+":2:1");
            var identity=fileStore.read(root,id,OP).fileIdentity().split(":");
            String node=NasInitializationApplicationService.digest("nas-intake-node-v1\0"+root.rootIdentity()+"\0"+identity[0]+"\0"+identity[1]);
            var reader=inventory.excludingVerifiedSystemDocument(new ResumableNasInventoryReader.Entry(ProjectMetadataDocument.FILE_NAME,
                PinnedDirectoryPort.Kind.FILE,payload.length,Instant.EPOCH,node,"PROJECT_SYSTEM_DOCUMENT"));
            boolean sawNewFirstFile=false;var nextCheckpoint=reader.begin(root);
            for(int page=0;page<20 && nextCheckpoint.pass()!=ResumableNasInventoryReader.Pass.COMPLETE;page++){
                var outcome=reader.next(root,nextCheckpoint,400,()->false);
                assertThat(outcome.failure()).isNull();nextCheckpoint=outcome.checkpoint();
                sawNewFirstFile|=outcome.entries().stream().anyMatch(e->e.relativePath().equals("document-1.txt"));
            }
            assertThat(sawNewFirstFile).isTrue();
            assertThat(nextCheckpoint.pass()).isEqualTo(ResumableNasInventoryReader.Pass.COMPLETE);
            assertThat(nextCheckpoint.totals().files()).isEqualTo(842);
            assertThat(nextCheckpoint.totals().excluded()).isEqualTo(1);
            assertThat(java.nio.file.Files.readAllBytes(props)).isEqualTo(payload);
            var afterAttributes=java.nio.file.Files.readAttributes(props,java.nio.file.attribute.BasicFileAttributes.class);
            assertThat(afterAttributes.fileKey()).isEqualTo(beforeAttributes.fileKey());
            assertThat(afterAttributes.lastModifiedTime()).isEqualTo(beforeAttributes.lastModifiedTime());
            assertThat(businessIdentity()).isEqualTo(priorIdentity);
        }
    }

}
