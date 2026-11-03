package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.auth.application.UnifiedSessionRevocationService;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;

@EnabledIfEnvironmentVariable(named="NAS_P2_MYSQL_URL", matches=".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NasIntakeWorkerMysqlIntegrationTest {
    static JdbcTemplate admin, jdbc;
    static DriverManagerDataSource source;
    static String schema;

    @BeforeAll static void database() {
        String url=System.getenv("NAS_P2_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) throw new IllegalStateException("Isolated MySQL required");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"root",""));
        schema="nas_intake_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");
        jdbc=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("112").load().migrate();
    }
    @AfterAll static void cleanup() { if(admin!=null&&schema!=null) admin.execute("DROP DATABASE `"+schema+"`"); }

    @Test @Order(1) void privateInventoryIsAppendOnlyAndCanHoldTheBoundedBinaryCheckpoint() {
        var before=jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(Flyway.configure().dataSource(source).locations("classpath:db/migration").target("113").load().migrate().migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=112 ORDER BY installed_rank")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='data_nas_intake_inventory' AND column_name='checkpoint_payload'",String.class)).isEqualTo("mediumblob");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources",Integer.class)).isZero();
        assertThat(Flyway.configure().dataSource(source).locations("classpath:db/migration").target("114").load().migrate().migrationsExecuted).isEqualTo(1);
    }

    @Test @Order(2) void pageAndPrivateCheckpointCommitTogetherAndOldLeaseCannotAppend() {
        var init=initialization();
        String code="INTAKE-"+UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Intake fixture','TEST')",code);
        long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS','/isolated/authority/project','PREFIX')",project);
        long mapping=jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
        var root=init.register(1,project,mapping,"a".repeat(64),"nas-rules-v1");
        var run=init.start(1,root.projectHandle(),0,"intake-durable-fixture","INITIALIZE");
        var lease=init.claim(1,root.projectHandle(),run.runHandle(),0,"isolated-fixture",60);
        var inventory=new NasIntakeInventoryRepository(new NamedParameterJdbcTemplate(source),new NasInitializationRepository(new NamedParameterJdbcTemplate(source)));
        var admitted=new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot(
            run.runHandle()+":1",java.nio.file.Path.of("/isolated/authority"),java.nio.file.Path.of("/isolated/authority/project"),
            "b".repeat(64),"a".repeat(64),"fixture","local");
        var reader=new com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader((r,d,a,n,l,m)->
            new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.DirectoryPage(
                r.authorityIdentity(),r.rootIdentity(),new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.DirectoryStamp("c".repeat(64),java.time.Instant.EPOCH),
                "d".repeat(64),1,n==null?java.util.List.of(new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Node("zero.bin",com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Kind.FILE,0,java.time.Instant.EPOCH,"e".repeat(64),true)):java.util.List.of(),true),
            com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.Limits.defaults());
        var state=init.withLease(lease,(r,current)->inventory.loadOrCreate(lease,admitted,reader));
        var page=reader.next(admitted,state.checkpoint(),1,()->false);
        assertThat(page.entries()).hasSize(1);
        var next=init.withLease(lease,(r,current)->inventory.commitPage(r,lease,state,page));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_intake_entries WHERE run_handle=?",Integer.class,run.runHandle())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT checkpoint_cursor FROM data_nas_initialization_runs WHERE run_handle=?",String.class,run.runHandle())).isEmpty();
        assertThatThrownBy(()->init.withLease(lease,(r,current)->inventory.commitPage(r,lease,state,page)))
            .hasFieldOrPropertyWithValue("code","NAS_INITIALIZATION_LEASE_LOST");
        var paused=init.pause(1,root.projectHandle(),run.runHandle(),next.rowVersion());
        assertThat(paused.progress().observed()).isEqualTo(1);
        assertThatThrownBy(()->init.withLease(next,(r,current)->inventory.commitPage(r,next,state,page)))
            .hasFieldOrPropertyWithValue("code","NAS_INITIALIZATION_LEASE_LOST");
        assertThat(jdbc.queryForObject("SELECT page_sequence FROM data_nas_intake_inventory WHERE run_handle=?",Long.class,run.runHandle())).isEqualTo(1);
    }

    static NasInitializationApplicationService initialization() {
        var named=new NamedParameterJdbcTemplate(source);
        var locks=new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        var roles=new SystemRoleApplicationService(new SystemRoleRepository(named),mock(UnifiedSessionRevocationService.class),locks);
        return new NasInitializationApplicationService(new NasInitializationRepository(named),roles,locks,
            new AuditLogApplicationService(new AuditLogRepository(named),new ObjectMapper()),new DataSourceTransactionManager(source),
            new AssetPathMappingRepository(named),true);
    }

    @Test @Order(3) void canonicalRegistrationKeepsEmptyDirectoriesAndEveryOrdinaryExtension() {
        String code="CANON-"+UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Canonical fixture','TEST')",code);
        long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS','/isolated/authority/canonical','PREFIX')",project);
        long mapping=jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
        var named=new NamedParameterJdbcTemplate(source);
        var directories=new com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository(named);
        var transaction=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.execute(ignored->directories.ensureLegacyNasWorkspace(project,"Canonical fixture",1L));
        var publisher=new NasIntakeCanonicalPublisher(new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named),
            new com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService(named),directories,
            new com.zhuoyu.delivery.datasteward.change.ProjectChangeRepository(named));
        var now=java.time.Instant.parse("2026-11-02T00:00:00Z");
        var directory=new NasIntakeInventoryRepository.WorkEntry("nsr_"+UUID.randomUUID(),1,"a".repeat(64),"empty","DIRECTORY",0,now,"b".repeat(64),null,0);
        var mappingView=new com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse(mapping,project,null,null,"NAS","/isolated/authority/canonical","PREFIX",true,0,null,null);
        transaction.execute(ignored->{publisher.register(project,1,mappingView,directory);return null;});
        for(String name:java.util.List.of("zero.bin","business.db","backup.bak","extensionless","未知.osgb")) {
            var entry=new NasIntakeInventoryRepository.WorkEntry(directory.runHandle(),1,"c".repeat(64),name,"FILE",0,now,"d".repeat(64),null,0);
            long file=transaction.execute(ignored->publisher.register(project,1,mappingView,entry));
            Long repeated=transaction.execute(ignored->publisher.register(project,1,mappingView,entry));
            assertThat(repeated).isEqualTo(file);
            assertThat(jdbc.queryForObject("SELECT stable_observation_count FROM data_file_source_bindings WHERE file_id=?",Integer.class,file)).isGreaterThanOrEqualTo(2);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?",Integer.class,project)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_directory_records WHERE project_id=?",Integer.class,project)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=? AND logical_directory_id IS NULL",Integer.class,project)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_revisions WHERE project_id=?",Integer.class,project)).isZero();
    }

    @Test @Order(4) void freshProcessorInstancesConsumeOneRunAndPublishAnEmptyDirectoryManifest() throws Exception {
        var named=new NamedParameterJdbcTemplate(source);
        var init=initialization();
        String code="WORKER-"+UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Worker fixture','TEST')",code);
        long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS','/isolated/authority/worker','PREFIX')",project);
        long mapping=jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
        var root=init.register(1,project,mapping,"f".repeat(64),"nas-rules-v1");
        var run=init.start(1,root.projectHandle(),0,"worker-durable-fixture","INITIALIZE");
        var directories=new com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository(named);
        var tx=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(source));
        tx.execute(ignored->directories.ensureLegacyNasWorkspace(project,"Worker fixture",1L));
        var scanner=mock(NasProjectRootScanner.class);
        org.mockito.Mockito.when(scanner.admitWorkerRoot(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(call->new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot(call.getArgument(2),
                java.nio.file.Path.of("/isolated/authority"),java.nio.file.Path.of("/isolated/authority/worker"),"b".repeat(64),"f".repeat(64),"fixture","local"));
        var store=mock(com.zhuoyu.delivery.datasteward.storage.StorageService.class);
        org.mockito.Mockito.when(store.storeNasDirectoryManifest(org.mockito.ArgumentMatchers.eq(project),org.mockito.ArgumentMatchers.eq(run.runHandle()),
            org.mockito.ArgumentMatchers.eq(1L),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(call->{var payload=(java.nio.file.Path)call.getArgument(3);assertThat(java.nio.file.Files.readString(payload)).contains("empty-child");
                return new com.zhuoyu.delivery.datasteward.storage.StorageService.NasDirectoryManifest("fixture","private-manifest",call.getArgument(5),call.getArgument(4));});
        var temporary=java.nio.file.Files.createTempDirectory("nas-intake-worker-test-");
        try {
            for(int step=0;step<30 && init.get(1,root.projectHandle(),run.runHandle()).status()!=com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.COMPLETED;step++) {
                var reader=new com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader((r,d,a,n,l,m)-> {
                    boolean top=d.isEmpty();
                    var stamp=new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.DirectoryStamp((top?"c":"d").repeat(64),java.time.Instant.EPOCH);
                    return new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.DirectoryPage(r.authorityIdentity(),r.rootIdentity(),stamp,"e".repeat(64),top?1:0,
                        top&&n==null?java.util.List.of(new com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Node("empty-child",com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Kind.DIRECTORY,0,java.time.Instant.EPOCH,"d".repeat(64),true)):java.util.List.of(),true);
                },com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.Limits.defaults());
                var repository=new NasInitializationRepository(named);
                var processor=new NasProjectIntakeProcessor(init,repository,new NasIntakeInventoryRepository(named,repository),new AssetPathMappingRepository(named),scanner,reader,
                    new NasIntakeCanonicalPublisher(new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named),new com.zhuoyu.delivery.datasteward.asset.application.DynamicNasSourceBindingService(named),directories,new com.zhuoyu.delivery.datasteward.change.ProjectChangeRepository(named)),
                    null,null,store,new ObjectMapper(),temporary,1,
                    new com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate(
                        com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate.Mode.OPEN));
                // Claim selection also contains earlier fixtures: only this newly started run is eligible.
                jdbc.update("UPDATE data_nas_initialization_runs SET status='CANCELLED',lease_token_digest=NULL,lease_expires_at=NULL,worker_handle=NULL WHERE run_handle<>? AND status IN ('QUEUED','RUNNING')",run.runHandle());
                assertThat(processor.runOne("new-process-"+step)).isTrue();
            }
            var completed=init.get(1,root.projectHandle(),run.runHandle());
            assertThat(completed.status()).isEqualTo(com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.COMPLETED);
            assertThat(completed.progress().inventoryComplete()).isTrue();
            assertThat(completed.progress().totalFiles()).isZero();
            assertThat(jdbc.queryForObject("SELECT published_generation FROM data_nas_initialization_roots WHERE project_id=?",Long.class,project)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_runs WHERE project_id=?",Integer.class,project)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_directory_records WHERE project_id=?",Integer.class,project)).isEqualTo(2);
        } finally {try(var paths=java.nio.file.Files.list(temporary)){assertThat(paths.count()).isZero();}java.nio.file.Files.delete(temporary);}
    }

    @Test @Order(5) void disabledProjectFencesTheWorkerBeforeAnyMetadataWrite() {
        var init=initialization();
        String code="STOPPED-"+UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Stopped fixture','TEST')",code);
        long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS','/isolated/authority/stopped','PREFIX')",project);
        long mapping=jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
        var root=init.register(1,project,mapping,"9".repeat(64),"nas-rules-v1");
        var run=init.start(1,root.projectHandle(),0,"stopped-project-fixture","INITIALIZE");
        var lease=init.claim(1,root.projectHandle(),run.runHandle(),0,"stopped-worker",120);
        jdbc.update("UPDATE core_projects SET status='INACTIVE' WHERE id=?",project);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(()->init.withLease(lease,(r,current)->calls.incrementAndGet()))
            .hasFieldOrPropertyWithValue("code","CORE_PROJECT_ROLE_ASSIGN_FORBIDDEN");
        assertThat(calls.get()).isZero();
    }

    @Test @Order(7) void pureSecurityBlockRejectsBothRecoveryCommandsWithoutChangingEvidenceOrAudit() {
        var fixture=securityFixture("VERIFIED");
        var init=initialization();
        var beforeRun=jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?",fixture.run());
        var beforeEntries=jdbc.queryForList("SELECT * FROM data_nas_intake_entries WHERE run_handle=? ORDER BY entry_sequence",fixture.run());
        long beforeAudit=jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=?",Long.class,fixture.run());
        long beforeEvents=jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events WHERE run_handle=?",Long.class,fixture.run());
        var view=init.get(1,fixture.projectHandle(),fixture.run());
        assertThat(view.progress().problem()).isEqualTo(1);
        assertThat(view.canResume()).isFalse();
        assertThat(view.canRetry()).isFalse();
        assertThatThrownBy(()->init.resume(1,fixture.projectHandle(),fixture.run(),0))
            .hasFieldOrPropertyWithValue("code","NAS_INITIALIZATION_SECURITY_BLOCKED");
        assertThatThrownBy(()->init.retryFailed(1,fixture.projectHandle(),fixture.run(),0,fixture.identity()))
            .hasFieldOrPropertyWithValue("code","NAS_INITIALIZATION_SECURITY_BLOCKED");
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?",fixture.run())).isEqualTo(beforeRun);
        assertThat(jdbc.queryForList("SELECT * FROM data_nas_intake_entries WHERE run_handle=? ORDER BY entry_sequence",fixture.run())).isEqualTo(beforeEntries);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=?",Long.class,fixture.run())).isEqualTo(beforeAudit);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events WHERE run_handle=?",Long.class,fixture.run())).isEqualTo(beforeEvents);
    }

    @Test @Order(8) void mixedRetryOnlyResetsRecoverableFilesAndReturnsTheRemainingSecurityCount() {
        var fixture=securityFixture("FAILED");
        var init=initialization();
        var blocked=jdbc.queryForMap("SELECT * FROM data_nas_intake_entries WHERE run_handle=? AND entry_sequence=1",fixture.run());
        assertThat(init.get(1,fixture.projectHandle(),fixture.run()).progress().problem()).isEqualTo(2);
        var after=init.retryFailed(1,fixture.projectHandle(),fixture.run(),0,fixture.identity());
        assertThat(after.status().name()).isEqualTo("QUEUED");
        assertThat(after.progress().problem()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT problem_count FROM data_nas_initialization_runs WHERE run_handle=?",Long.class,fixture.run())).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_intake_entries WHERE run_handle=? AND entry_sequence=1",fixture.run())).isEqualTo(blocked);
        var retried=jdbc.queryForMap("SELECT publication_state,effective_failures,failure_code,retry_after FROM data_nas_intake_entries WHERE run_handle=? AND entry_sequence=2",fixture.run());
        assertThat(retried.get("publication_state")).isEqualTo("REGISTERED");
        assertThat(((Number)retried.get("effective_failures")).intValue()).isZero();
        assertThat(retried.get("failure_code")).isNull();
        assertThat(retried.get("retry_after")).isNull();
        assertThat(init.retryFailed(1,fixture.projectHandle(),fixture.run(),0,fixture.identity())).isEqualTo(after);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_audit_logs WHERE target_id=? AND action_code='nas.initialization.retry-failed'",Long.class,fixture.run())).isEqualTo(1);
    }

    @Test @Order(9) void mixedPausedRunResumesPendingWorkWithoutClearingSecurityEvidence() {
        var fixture=securityFixture("WAITING");
        jdbc.update("UPDATE data_nas_initialization_runs SET status='PAUSED' WHERE run_handle=?",fixture.run());
        var entries=jdbc.queryForList("SELECT * FROM data_nas_intake_entries WHERE run_handle=? ORDER BY entry_sequence",fixture.run());
        var init=initialization();
        assertThat(init.get(1,fixture.projectHandle(),fixture.run()).canResume()).isTrue();
        assertThat(init.resume(1,fixture.projectHandle(),fixture.run(),0).status().name()).isEqualTo("QUEUED");
        assertThat(jdbc.queryForList("SELECT * FROM data_nas_intake_entries WHERE run_handle=? ORDER BY entry_sequence",fixture.run())).isEqualTo(entries);
    }

    private static SecurityFixture securityFixture(String otherState) {
        String code="SECURITY-"+UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Security recovery fixture','TEST')",code);
        long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')",project,"/isolated/security/"+code);
        long mapping=jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
        var init=initialization();
        String identity=String.format("%064x",project);
        var root=init.register(1,project,mapping,identity,"nas-rules-v1");
        var run=init.start(1,root.projectHandle(),0,"security-fixture","INITIALIZE");
        jdbc.update("""
            UPDATE data_nas_initialization_runs SET status='FAILED',phase='OBJECTIFY',inventory_complete=1,
              observed_count=2,eligible_count=2,observed_bytes=2,total_file_count=2,total_size_bytes=2
            WHERE run_handle=?
            """,run.runHandle());
        jdbc.update("""
            INSERT INTO data_nas_intake_inventory(run_handle,scan_epoch,checkpoint_payload,checkpoint_digest,inventory_pass,inventory_digest)
            VALUES (?,1,? ,?,'COMPLETE',?)
            """,run.runHandle(),new byte[]{1},"a".repeat(64),"b".repeat(64));
        for(int sequence=1;sequence<=2;sequence++) {
            String asset=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO data_file_resources(project_id,asset_uuid,original_name,file_kind,size_bytes,storage_uri) VALUES (?,?,'fixture.bin','OTHER',1,?)",project,asset,"fixture://security/"+asset);
            long file=jdbc.queryForObject("SELECT id FROM data_file_resources WHERE asset_uuid=?",Long.class,asset);
            String state=sequence==1?"SECURITY_BLOCKED":otherState;
            jdbc.update("""
                INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_sequence,path_digest,relative_path,entry_kind,
                  size_bytes,modified_epoch_second,modified_nano,publication_state,file_id,failure_code,effective_failures)
                VALUES (?,1,?,?,?,'FILE',1,1,0,?,?,?,?)
                """,run.runHandle(),sequence,String.valueOf(sequence).repeat(64),"fixture-"+sequence+".bin",state,file,
                sequence==1?"STORAGE_CONTENT_SAFETY_REJECTED":"NAS_INTAKE_PROCESSING_FAILED",sequence==1?0:3);
        }
        return new SecurityFixture(root.projectHandle(),run.runHandle(),identity);
    }

    private record SecurityFixture(String projectHandle,String run,String identity) {}

    @Test @Order(6) void multipleProjectRoleGrantsCannotDuplicateFilesOrConsumePaginationSlots() {
        String code="ROLES-"+UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Role fixture','TEST')",code);
        long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
        long role=jdbc.queryForObject("SELECT id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0",Long.class);
        for(String grant:java.util.List.of("MANUAL","SYSTEM_SUPER_ADMIN"))
            jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id,grant_source,created_by,updated_by) VALUES (1,?,?,?,1,1)",project,role,grant);
        var repository=new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(new NamedParameterJdbcTemplate(source));
        long first=repository.insertFileAsset(project,"one.txt","OTHER",7L,"fixture://"+UUID.randomUUID(),"NAS","one",null,null,"V1","NAS","TEST",1L);
        long second=repository.insertFileAsset(project,"two.txt","OTHER",9L,"fixture://"+UUID.randomUUID(),"NAS","two",null,null,"V1","NAS","TEST",1L);
        assertThat(repository.countFiles(1L,project,null,null,null,null,null,null,null,null)).isEqualTo(2);
        assertThat(repository.listFiles(1L,project,null,null,null,null,null,null,null,null,0,100))
            .extracting(com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse::fileId).containsExactly(second,first);
        assertThat(repository.listFiles(1L,project,null,null,null,null,null,null,null,null,1,1))
            .extracting(com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse::fileId).containsExactly(first);
        assertThat(repository.listFileById(1L,first)).hasSize(1);
        assertThat(repository.listFiles(999999L,project,null,null,null,null,null,null,null,null,0,100)).isEmpty();
        repository.markNasInventoryDraft(project,second,1);
        assertThat(repository.countFiles(1L,project,null,null,null,null,null,null,null,null)).isEqualTo(1);
        assertThat(repository.listFiles(1L,project,null,null,null,null,null,null,null,null,0,100))
            .extracting(com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse::fileId).containsExactly(first);
        repository.insertFileAsset(project,"one.ifc","MODEL",12L,"fixture://"+UUID.randomUUID(),"NAS","model",null,null,"V1","NAS","TEST",1L);
        assertThat(repository.listModels(1L,null,project,null)).hasSize(1);
    }
}
