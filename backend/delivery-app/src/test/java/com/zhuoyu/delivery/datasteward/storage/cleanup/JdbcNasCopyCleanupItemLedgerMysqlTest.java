package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Lease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupCommandLedger.Operation;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupItemLedger.ItemLease;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.*;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Full real V1..V115, Proof SQL, Inspector and InnoDB locks. Only NAS bytes/scanning are mocked. */
@EnabledIfEnvironmentVariable(named="NAS_COPY_ITEM_LEDGER_MYSQL_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JdbcNasCopyCleanupItemLedgerMysqlTest {
    private static final String HASH="a".repeat(64),PROVIDER="e".repeat(64);
    private Path evidenceDirectory;
    private String expectedUuid;
    private final Map<String,Object> evidence=new LinkedHashMap<>();
    private JdbcTemplate admin,sql;
    private DriverManagerDataSource source;
    private String schema;
    private boolean created;
    private long actor;

    @BeforeAll void createOnlyFreshOwnedSchema() throws Exception {
        String url=System.getenv("NAS_COPY_ITEM_LEDGER_MYSQL_URL"),password=System.getenv("NAS_COPY_ITEM_LEDGER_MYSQL_PASSWORD");
        expectedUuid=System.getenv("NAS_COPY_ITEM_LEDGER_MYSQL_EXPECTED_UUID");
        String output=System.getProperty("nas.copy.item.evidence");
        requireFixtureInputs(url,expectedUuid,output);evidenceDirectory=Path.of(output);
        assertThat(evidenceDirectory.toRealPath()).isEqualTo(evidenceDirectory);
        assertThat(Files.getPosixFilePermissions(evidenceDirectory)).isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        assertThat(password).isNotNull().isNotBlank();
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"root",password));requireServer();
        assertThat(admin.queryForObject("SELECT @@performance_schema",Integer.class)).isEqualTo(1);
        schema="ncc_item_test_"+java.util.UUID.randomUUID().toString().replace("-","");
        assertThat(schema).matches("ncc_item_test_[0-9a-f]{32}");
        evidence.put("serverUuid",expectedUuid);evidence.put("schema",schema);evidence.put("createdAt",Instant.now().toString());
        write("test-schema-intent.json",evidence);
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");created=true;
        source=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root",password);sql=new JdbcTemplate(source);
        var migrated=Flyway.configure().dataSource(source).locations("filesystem:backend/delivery-app/src/main/resources/db/migration")
            .target("115").cleanDisabled(true).baselineOnMigrate(false).outOfOrder(false).validateOnMigrate(true).load().migrate();
        assertThat(migrated.migrationsExecuted).isEqualTo(112);
        assertThat(sql.queryForObject("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history",Integer.class)).isEqualTo(115);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0",Long.class)).isZero();
        evidence.put("migrationsExecuted",migrated.migrationsExecuted);
        evidence.put("history",sql.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank"));
        actor=sql.queryForObject("SELECT id FROM core_users WHERE deleted=0 AND status='ACTIVE' ORDER BY id LIMIT 1",Long.class);
    }
    @AfterAll void removeOnlyOwnedRandomSchema() throws Exception {
        try {
            if(created){requireServer();assertThat(schema).matches("ncc_item_test_[0-9a-f]{32}");
                admin.execute("DROP DATABASE `"+schema+"`");
                long count=admin.queryForObject("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=?",Long.class,schema);
                evidence.put("schemaCountAfterDrop",count);assertThat(count).isZero();}
        } finally {
            evidence.put("finishedAt",Instant.now().toString());evidence.put("actualNasBytesRead",false);evidence.put("sdkCalls",0);
            evidence.put("realProofSql",true);evidence.put("realReferenceInspector",true);write("test-schema-result.json",evidence);
        }
    }

    static void requireFixtureInputs(String url,String expectedUuid,String output) {
        var match=java.util.regex.Pattern.compile("jdbc:mysql://127\\.0\\.0\\.1:([0-9]{4,5})/mysql\\?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC").matcher(url==null?"":url);
        if(!match.matches())throw new IllegalArgumentException("OWNED_LOOPBACK_URL_REQUIRED");
        int port=Integer.parseInt(match.group(1));
        if(port<1024||port>65535||Set.of(3306,54909,64427,55214,55215,60382,57690).contains(port))throw new IllegalArgumentException("PROTECTED_PORT_REJECTED");
        if(expectedUuid==null||!expectedUuid.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
            ||Set.of("9db65feb-4a2b-11f1-b59f-ba008cf53e47","3937c093-d6e3-11f1-8b29-5ad23e9d93c4","1ee18062-d697-11f1-9648-9abe0c02fcad",
                "664d7408-d6da-11f1-8eba-a2b669029979","6048df66-d71e-11f1-8c5b-627c4d7346af").contains(expectedUuid))throw new IllegalArgumentException("OWNED_UUID_REQUIRED");
        if(output==null||!Path.of(output).isAbsolute()||!Path.of(output).normalize().equals(Path.of(output)))throw new IllegalArgumentException("EXPLICIT_EVIDENCE_DIRECTORY_REQUIRED");
    }

    private void requireServer(){
        assertThat(admin.queryForObject("SELECT @@server_uuid",String.class)).isEqualTo(expectedUuid);
        assertThat(admin.queryForObject("SELECT VERSION()",String.class)).isEqualTo("8.0.39");
        assertThat(admin.queryForObject("SELECT @@event_scheduler",String.class)).isEqualTo("OFF");
        assertThat(admin.queryForObject("SELECT @@local_infile+@@log_bin",Integer.class)).isZero();
    }

    @Test void exactAbsenceAtomicallyTombstonesAuditsReceiptsAndOpensKeyWithoutResurrectingOldIdentity() throws Exception {
        try(var f=new Fixture(Instant.now())) {
            ItemLease claim=f.prepare();f.confirm(claim);
            assertThat(f.row()).containsEntry("status","ABSENT_CONFIRMED").containsEntry("lease_token_digest",null).containsEntry("lease_expires_at",null);
            assertThat(f.key()).containsEntry("state","OPEN").containsEntry("owner_item_handle",null);
            assertThat(sql.queryForObject("SELECT delete_token FROM data_storage_objects WHERE id=?",Long.class,f.object)).isEqualTo(f.object);
            assertThat(f.auditCount()).isEqualTo(2);
            assertThatThrownBy(()->sql.update("UPDATE data_storage_objects SET deleted=0,delete_token=0 WHERE id=?",f.object)).hasStackTraceContaining("NAS_COPY_OBJECT_RETIRED");
            assertThatThrownBy(()->sql.update("UPDATE data_nas_copy_cleanup_items SET status='READY' WHERE item_handle=?",f.item)).hasStackTraceContaining("NAS_COPY_RECEIPT_IMMUTABLE");
            assertThatThrownBy(()->sql.update("INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider) VALUES('MINIO','cleanup-item',?,'physical-version','NAS')",f.target.objectKey())).hasStackTraceContaining("NAS_COPY_PHYSICAL_VERSION_RETIRED");
            sql.update("INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,source_provider) VALUES('MINIO','cleanup-item',?,'new-physical-version','NAS')",f.target.objectKey());
            evidence.put("exactFinalizationAndRetirement",true);
        }
    }

    @Test void auditFailureAfterRealTombstoneRollsBackAllFourWrites() throws Exception {
        try(var f=new Fixture(Instant.now())) {
            ItemLease claim=f.prepare();var itemBefore=f.row();var keyBefore=f.key();long audits=f.auditCount();
            f.auditHook=r->{if(r.event().equals("ABSENCE_CONFIRMED"))throw new IllegalStateException("synthetic audit failure");};
            assertThatThrownBy(()->f.confirm(claim)).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_WRITE_UNAVAILABLE").hasNoCause();
            assertThat(f.row()).isEqualTo(itemBefore);assertThat(f.key()).isEqualTo(keyBefore);assertThat(f.auditCount()).isEqualTo(audits);
            assertThat(sql.queryForObject("SELECT deleted FROM data_storage_objects WHERE id=?",Integer.class,f.object)).isZero();
            evidence.put("auditRollbackWithRealTombstoneTrigger",true);
        }
    }

    @Test void secondConnectionNewReferenceWaitsForOwnedKeyFenceThenIsRejected() throws Exception {
        try(var f=new Fixture(Instant.now());Connection competitor=source.getConnection();var pool=Executors.newSingleThreadExecutor()) {
            try(var s=competitor.createStatement()){s.execute("SET SESSION innodb_lock_wait_timeout=10");}
            long id;try(var s=competitor.createStatement();var r=s.executeQuery("SELECT CONNECTION_ID()")){r.next();id=r.getLong(1);}
            var pending=new java.util.concurrent.atomic.AtomicReference<Future<Exception>>();
            tx().executeWithoutResult(status->{
                f.ledger.prepareDelete(f.command,f.item,1,f.target,PROVIDER,f.proof);
                pending.set(pool.submit(()->{
                    try(var s=competitor.prepareStatement("INSERT INTO data_file_object_versions(file_id,storage_object_id,version_no,checksum,size_bytes) VALUES(?,?,'race',?,3)")){
                        s.setLong(1,f.file);s.setLong(2,f.object);s.setString(3,HASH);s.executeUpdate();return null;
                    }catch(Exception e){return e;}
                }));
                awaitKeyLock(id,pending.get());
            });
            Exception failure=pending.get().get(15,TimeUnit.SECONDS);
            assertThat(failure).isNotNull().hasStackTraceContaining("NAS_COPY_KEY_FENCED");
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM data_file_object_versions WHERE storage_object_id=?",Long.class,f.object)).isZero();
            assertThat(f.key().get("state")).isEqualTo("FENCED");evidence.put("realSecondConnectionKeyFenceWait",true);
        }
    }

    @Test void aCommittedReferenceBeforeAdmissionPreventsIntentAndFenceOwnership() throws Exception {
        try(var f=new Fixture(Instant.now());Connection competitor=source.getConnection()) {
            try(var s=competitor.prepareStatement("INSERT INTO data_file_object_versions(file_id,storage_object_id,version_no,checksum,size_bytes) VALUES(?,?,'prior',?,3)")){
                s.setLong(1,f.file);s.setLong(2,f.object);s.setString(3,HASH);s.executeUpdate();}
            assertThatThrownBy(f::prepare).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_REFERENCES_NOT_CLEAR");
            assertThat(f.row()).containsEntry("status","READY").containsEntry("intent_digest",null);
            assertThat(f.key().get("state")).isEqualTo("OPEN");assertThat(f.auditCount()).isZero();
            evidence.put("referenceWonBeforeAdmission",true);
        }
    }

    @Test void actuallyExpiredLeaseCannotFinalizeAndRetryRecoversOnlyOriginalIntent() throws Exception {
        try(var f=new Fixture(Instant.now().minusSeconds(302))) {
            ItemLease old=f.prepare();String intent=(String)f.row().get("intent_digest");
            assertThat(sql.queryForObject("SELECT lease_expires_at<=UTC_TIMESTAMP(6) FROM data_nas_copy_cleanup_items WHERE item_handle=?",Integer.class,f.item)).isEqualTo(1);
            f.clock.value=Instant.now().truncatedTo(ChronoUnit.MICROS);f.refreshProof();
            assertThatThrownBy(()->f.confirm(old)).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_LEASE_LOST");
            f.command=tx().execute(s->f.commands.begin(f.plan,actor,"8".repeat(64),"9".repeat(64),f.manifest,2,Operation.RETRY,1)).lease();
            ItemLease recovered=tx().execute(s->f.ledger.recover(f.command,f.item,2,f.target,PROVIDER,f.proof));
            assertThat(f.row()).containsEntry("intent_digest",intent).containsEntry("status","OUTCOME_UNKNOWN");
            f.confirm(recovered);assertThat(f.row().get("status")).isEqualTo("ABSENT_CONFIRMED");
            assertThatThrownBy(()->f.confirm(old)).hasFieldOrPropertyWithValue("code","NAS_COPY_ITEM_LEASE_LOST");
            evidence.put("expiredLeaseRecoveryWithoutNewIntent",true);
        }
    }

    private void awaitKeyLock(long connection,Future<?> waiter) {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<deadline){
            assertThat(waiter.isDone()).isFalse();
            var locks=admin.queryForList("""
                SELECT requested.OBJECT_NAME AS objectName,requested.LOCK_MODE AS lockMode,requested.LOCK_STATUS AS lockStatus
                FROM performance_schema.data_lock_waits waiting
                JOIN performance_schema.data_locks requested ON requested.ENGINE=waiting.ENGINE
                  AND requested.ENGINE_LOCK_ID=waiting.REQUESTING_ENGINE_LOCK_ID
                JOIN performance_schema.threads thread ON thread.THREAD_ID=waiting.REQUESTING_THREAD_ID
                WHERE requested.OBJECT_SCHEMA=? AND requested.OBJECT_NAME='data_nas_copy_key_fences'
                  AND thread.PROCESSLIST_ID=?
                """,schema,connection);
            if(!locks.isEmpty()){evidence.put("keyLockWaitEvidence",locks);return;}
            try{Thread.sleep(10);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
        }throw new AssertionError("No actual key-fence InnoDB lock wait observed");
    }
    private TransactionTemplate tx(){var t=new TransactionTemplate(new DataSourceTransactionManager(source));t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);t.setTimeout(20);return t;}

    private final class Fixture implements AutoCloseable {
        final MutableClock clock;
        final long project,file,binding,object;
        final Target target;
        final String plan,item,manifest;
        final NasCopyCleanupNasProofService proofService;
        final JdbcNasCopyCleanupCommandLedger commands;
        final JdbcNasCopyCleanupItemLedger ledger;
        VerifiedNasProof proof;Lease command;
        Consumer<JdbcNasCopyCleanupItemLedger.Receipt> auditHook=r->{};
        Fixture(Instant time) {
            clock=new MutableClock(time);Instant old=clock.instant().minusSeconds(3600),cutoff=clock.instant().minusSeconds(60);
            String code="ITEM-"+java.util.UUID.randomUUID(),asset=java.util.UUID.randomUUID().toString(),locator="/isolated/not-opened/"+asset,path=digest(locator),key="fixture/"+asset;
            sql.update("INSERT INTO core_projects(code,name,industry_type) VALUES(?,'Item ledger SQL fixture','TEST')",code);
            project=sql.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
            sql.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES(?,'NAS',?,'PREFIX')",project,locator);
            long mapping=sql.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
            sql.update("INSERT INTO data_file_resources(project_id,asset_uuid,original_name,file_kind,size_bytes,storage_provider,storage_uri,checksum) VALUES(?,?,'item.bin','OTHER',3,'NAS',?,?)",project,asset,locator,HASH);
            file=sql.queryForObject("SELECT id FROM data_file_resources WHERE asset_uuid=?",Long.class,asset);
            sql.update("""
                INSERT INTO data_file_source_bindings(file_id,asset_uuid,project_id,mapping_id,source_locator,source_path_digest,
                    size_bytes,source_mtime_millis,checksum,content_state,stable_observation_count,row_version)
                VALUES(?,?,?,?,?,?,3,1000,?,'IN_SYNC',2,2)
                """,file,asset,project,mapping,locator,path,HASH);
            binding=sql.queryForObject("SELECT id FROM data_file_source_bindings WHERE file_id=?",Long.class,file);
            sql.update("""
                INSERT INTO data_storage_objects(provider,bucket,object_key,object_version,etag,checksum,size_bytes,source_provider,
                  source_uri_digest,source_path_digest,storage_state,migration_status,created_at,updated_at,last_verified_at)
                VALUES('MINIO','cleanup-item',?,'physical-version','etag-one',?,3,'NAS',?,?,'OBJECT_STORED','COMPLETED',?,?,?)
                """,key,HASH,path,path,Timestamp.from(old),Timestamp.from(old),Timestamp.from(old));
            object=sql.queryForObject("SELECT id FROM data_storage_objects WHERE bucket='cleanup-item' AND object_key=?",Long.class,key);
            sql.update("""
                INSERT INTO data_object_migration_tasks(project_id,file_id,target_object_id,source_provider,target_provider,
                  source_uri_digest,source_path_digest,migration_status,storage_state,created_at,updated_at,started_at,completed_at,last_verified_at)
                VALUES(?,?,?,'NAS','MINIO',?,?,'COMPLETED','OBJECT_STORED',?,?,?,?,?)
                """,project,file,object,path,path,Timestamp.from(old),Timestamp.from(old),Timestamp.from(old),Timestamp.from(old),Timestamp.from(old));
            target=new Target(object,"MINIO","cleanup-item",key,"physical-version","etag-one",HASH,3);
            var verifier=mock(NasGenerationContentSafetyVerifier.class);var content=mock(VerifiedContent.class);
            when(verifier.prepareForIntake(project,file)).thenReturn(content);
            when(content.proof()).thenAnswer(i->new NasGenerationContentSafetyVerifier.Proof(binding,2,3,1000,HASH,clock.instant()));
            var jdbc=new NamedParameterJdbcTemplate(source);proofService=new NasCopyCleanupNasProofService(jdbc,verifier);refreshProof();
            var writer=new JdbcNasCopyCleanupPlanWriter(jdbc,clock);
            var objectTimes=sql.queryForMap("SELECT created_at,updated_at FROM data_storage_objects WHERE id=?",object);
            var snapshot=new JdbcNasCopyCleanupPlanWriter.Snapshot(file,binding,2,1000,path,path,proof.observedAt(),target,
                ((Timestamp)objectTimes.get("created_at")).toInstant(),((Timestamp)objectTimes.get("updated_at")).toInstant(),PROVIDER,NasCopyCleanupPolicy.ItemState.READY,null,proof);
            var request=new JdbcNasCopyCleanupPlanWriter.Request(project,actor,"1".repeat(64),JdbcNasCopyCleanupPlanWriter.requestDigest(project,actor,cutoff,3,List.of(object)),cutoff,3,List.of(snapshot));
            JdbcNasCopyCleanupPlanWriter.Created created;
            try { created=tx().execute(s->writer.create(request,r->{})); }
            catch(com.zhuoyu.delivery.shared.exception.BusinessException rejected) { throw new AssertionError("PLAN_WRITER_FIXTURE_"+rejected.getCode()); }
            plan=created.planHandle();manifest=created.manifestDigest();
            item=sql.queryForObject("SELECT item_handle FROM data_nas_copy_cleanup_items WHERE plan_handle=?",String.class,plan);
            commands=new JdbcNasCopyCleanupCommandLedger(jdbc,clock);
            ledger=new JdbcNasCopyCleanupItemLedger(jdbc,clock,commands,new NasCopyCleanupReferenceInspector(jdbc,clock),(p,a)->{
                assertThat(p).isEqualTo(project);assertThat(a).isEqualTo(actor);
                NasCopyCleanupPolicy.require(sql.queryForObject("SELECT COUNT(*) FROM core_users WHERE id=? AND deleted=0 AND status='ACTIVE'",Long.class,a)==1,"NAS_COPY_ACCESS_REVOKED");
                NasCopyCleanupPolicy.require(sql.queryForObject("SELECT COUNT(*) FROM core_projects WHERE id=? AND deleted=0 AND status='ACTIVE'",Long.class,p)==1,"NAS_COPY_ACCESS_REVOKED");
            },r->{sql.update("INSERT INTO core_audit_logs(project_id,module_code,action_code,target_type,target_id,operator_id,trace_id,details_json) VALUES(?,'nas-copy-cleanup','item-ledger-test','NAS_COPY_CLEANUP_ITEM',?,?,?,'{}')",project,item,actor,java.util.UUID.randomUUID().toString());auditHook.accept(r);});
            command=tx().execute(s->commands.begin(plan,actor,"3".repeat(64),"4".repeat(64),manifest,1,Operation.EXECUTE,1)).lease();
        }
        void refreshProof(){if(proof!=null)proof.close();proof=proofService.prove(project,file,binding,2,3,1000,HASH);}
        ItemLease prepare(){return tx().execute(s->ledger.prepareDelete(command,item,1,target,PROVIDER,proof));}
        void confirm(ItemLease claim){tx().executeWithoutResult(s->ledger.confirmAbsent(command,claim,proof,PROVIDER,new Observation(target,State.ABSENT_EXACT,PROVIDER,clock.instant())));}
        Map<String,Object> row(){return sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE item_handle=?",item);}
        Map<String,Object> key(){return sql.queryForMap("SELECT * FROM data_nas_copy_key_fences WHERE key_digest=?",target.keyDigest());}
        long auditCount(){return sql.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE action_code='item-ledger-test' AND target_id=?",Long.class,item);}
        @Override public void close(){if(proof!=null)proof.close();}
    }
    private static String digest(String s){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new AssertionError(e);}}
    private void write(String name,Object value)throws Exception{Files.writeString(evidenceDirectory.resolve(name),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(value),StandardOpenOption.CREATE_NEW);}
    private static final class MutableClock extends Clock {
        Instant value;MutableClock(Instant value){this.value=value.truncatedTo(ChronoUnit.MICROS);}
        @Override public Instant instant(){return value;}@Override public ZoneId getZone(){return ZoneOffset.UTC;}@Override public Clock withZone(ZoneId zone){return this;}
    }
}
