package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.InventoryCheckpointCodec;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named="NAS_CURRENT_MYSQL_URL",matches=".+")
class NasIntakeSourceRefreshMysqlTest {
    static JdbcTemplate admin,jdbc;static DriverManagerDataSource source;static String schema;
    @BeforeAll static void database() throws Exception {
        String url=System.getenv("NAS_CURRENT_MYSQL_URL");admin=new JdbcTemplate(NasIntakeMysqlTestGuard.verify(url));
        schema="nas_refresh_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");jdbc=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("115").load().migrate();
    }
    @AfterAll static void cleanup(){if(admin!=null && schema!=null)admin.execute("DROP DATABASE `"+schema+"`");}

    @Test void sourceChangeStartsANewInventoryEpochWithoutDiscardingPublishedFilesOrOldEntries() {
        var fixture=fixture();var runs=new NasInitializationRepository(new NamedParameterJdbcTemplate(source));
        var inventory=new NasIntakeInventoryRepository(new NamedParameterJdbcTemplate(source),runs);
        var reader=new ResumableNasInventoryReader(mock(PinnedDirectoryPort.class),ResumableNasInventoryReader.Limits.defaults());
        var beforeFile=jdbc.queryForMap("SELECT * FROM data_file_resources WHERE id=?",fixture.id());
        var beforeEntries=jdbc.queryForList("SELECT * FROM data_nas_intake_entries WHERE run_handle=? ORDER BY entry_sequence",fixture.lease().runHandle());
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);

        var next=tx.execute(ignored->inventory.restartChangedSource(runs.root(fixture.lease().projectHandle(),true),
            fixture.lease(),fixture.entry(),fixture.admitted(),reader));

        assertThat(next.rowVersion()).isEqualTo(1);
        assertThat(next.epoch()).isEqualTo(fixture.lease().epoch());
        assertThat(jdbc.queryForMap("SELECT phase,observed_count,verified_count,inventory_complete,total_file_count FROM data_nas_initialization_runs WHERE run_handle=?",next.runHandle()))
            .containsEntry("phase","INVENTORY").containsEntry("total_file_count",null);
        assertThat(jdbc.queryForObject("SELECT observed_count+verified_count+inventory_complete FROM data_nas_initialization_runs WHERE run_handle=?",Long.class,next.runHandle())).isZero();
        var stored=jdbc.queryForMap("SELECT * FROM data_nas_intake_inventory WHERE run_handle=?",next.runHandle());
        assertThat(((Number)stored.get("scan_epoch")).longValue()).isEqualTo(2);
        assertThat(((Number)stored.get("restart_count")).longValue()).isEqualTo(1);
        assertThat(stored.get("inventory_pass")).isEqualTo("ENUMERATE");
        assertThat(stored.get("retry_after")).isNotNull();
        assertThat(InventoryCheckpointCodec.decode((byte[])stored.get("checkpoint_payload")).pass())
            .isEqualTo(ResumableNasInventoryReader.Pass.ENUMERATE);
        assertThat(jdbc.queryForMap("SELECT * FROM data_file_resources WHERE id=?",fixture.id())).isEqualTo(beforeFile);
        assertThat(jdbc.queryForList("SELECT * FROM data_nas_intake_entries WHERE run_handle=? ORDER BY entry_sequence",next.runHandle())).isEqualTo(beforeEntries);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_intake_entries WHERE run_handle=? AND scan_epoch=2",Long.class,next.runHandle())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events WHERE run_handle=? AND run_row_version=1",Long.class,next.runHandle())).isEqualTo(1);
    }

    @Test void threePriorRestartsFailExplicitlyWithoutResettingTheBudgetOrChangingEvidence() {
        var fixture=fixture();var runs=new NasInitializationRepository(new NamedParameterJdbcTemplate(source));
        var inventory=new NasIntakeInventoryRepository(new NamedParameterJdbcTemplate(source),runs);
        var reader=new ResumableNasInventoryReader(mock(PinnedDirectoryPort.class),ResumableNasInventoryReader.Limits.defaults());
        jdbc.update("UPDATE data_nas_intake_inventory SET restart_count=3 WHERE run_handle=?",fixture.lease().runHandle());
        var before=jdbc.queryForMap("SELECT scan_epoch,restart_count,inventory_pass,HEX(checkpoint_payload) AS payload FROM data_nas_intake_inventory WHERE run_handle=?",fixture.lease().runHandle());
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(()->tx.execute(ignored->inventory.restartChangedSource(runs.root(fixture.lease().projectHandle(),true),
            fixture.lease(),fixture.entry(),fixture.admitted(),reader)))
            .hasFieldOrPropertyWithValue("code","NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING");
        assertThat(jdbc.queryForMap("SELECT scan_epoch,restart_count,inventory_pass,HEX(checkpoint_payload) AS payload FROM data_nas_intake_inventory WHERE run_handle=?",fixture.lease().runHandle())).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT row_version FROM data_nas_initialization_runs WHERE run_handle=?",Long.class,fixture.lease().runHandle())).isZero();
    }

    @Test void failureBetweenInventoryAndRunResetRollsBackBothRecordsAndKeepsOldEntries() {
        var fixture=fixture();var runs=spy(new NasInitializationRepository(new NamedParameterJdbcTemplate(source)));
        var inventory=new NasIntakeInventoryRepository(new NamedParameterJdbcTemplate(source),runs);
        var reader=new ResumableNasInventoryReader(mock(PinnedDirectoryPort.class),ResumableNasInventoryReader.Limits.defaults());
        var beforeInventory=inventoryState(fixture.lease().runHandle());
        var beforeRun=jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?",fixture.lease().runHandle());
        doThrow(new IllegalStateException("isolated reset failure")).when(runs).resetAfterSourceChange(any(),eq(fixture.lease()));
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(()->tx.execute(ignored->inventory.restartChangedSource(runs.root(fixture.lease().projectHandle(),true),
            fixture.lease(),fixture.entry(),fixture.admitted(),reader))).hasMessage("isolated reset failure");
        assertThat(inventoryState(fixture.lease().runHandle())).isEqualTo(beforeInventory);
        assertThat(jdbc.queryForMap("SELECT * FROM data_nas_initialization_runs WHERE run_handle=?",fixture.lease().runHandle())).isEqualTo(beforeRun);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_intake_entries WHERE run_handle=? AND scan_epoch=1",Long.class,fixture.lease().runHandle())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events WHERE run_handle=?",Long.class,fixture.lease().runHandle())).isZero();
    }

    @Test void concurrentSourceFailuresCanCommitOnlyOneNewEpochAndTheOldLeaseCannotReplay() throws Exception {
        var fixture=fixture();var runs=new NasInitializationRepository(new NamedParameterJdbcTemplate(source));
        var inventory=new NasIntakeInventoryRepository(new NamedParameterJdbcTemplate(source),runs);
        var reader=new ResumableNasInventoryReader(mock(PinnedDirectoryPort.class),ResumableNasInventoryReader.Limits.defaults());
        var start=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var futures=new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for(int i=0;i<2;i++)futures.add(pool.submit(()->{
                start.await();var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
                tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);tx.setTimeout(5);
                try {tx.execute(ignored->inventory.restartChangedSource(runs.root(fixture.lease().projectHandle(),true),
                    fixture.lease(),fixture.entry(),fixture.admitted(),reader));return "COMMITTED";}
                catch(com.zhuoyu.delivery.shared.exception.BusinessException fenced){return fenced.getCode();}
            }));
            start.countDown();var outcomes=new java.util.ArrayList<String>();
            for(var future:futures)outcomes.add(future.get(10,java.util.concurrent.TimeUnit.SECONDS));
            assertThat(outcomes).containsExactlyInAnyOrder("COMMITTED","NAS_INITIALIZATION_LEASE_LOST");
        }
        var state=inventoryState(fixture.lease().runHandle());
        assertThat(((Number)state.get("scan_epoch")).longValue()).isEqualTo(2);
        assertThat(((Number)state.get("restart_count")).longValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_nas_initialization_events WHERE run_handle=?",Long.class,fixture.lease().runHandle())).isEqualTo(1);
    }

    @Test void expiredLeasesCannotResetInventoryEvenWhenTheirFileSnapshotStillMatches() {
        var fixture=fixture();var runs=new NasInitializationRepository(new NamedParameterJdbcTemplate(source));
        var inventory=new NasIntakeInventoryRepository(new NamedParameterJdbcTemplate(source),runs);
        var reader=new ResumableNasInventoryReader(mock(PinnedDirectoryPort.class),ResumableNasInventoryReader.Limits.defaults());
        jdbc.update("UPDATE data_nas_initialization_runs SET lease_expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE run_handle=?",fixture.lease().runHandle());
        var before=inventoryState(fixture.lease().runHandle());
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(()->tx.execute(ignored->inventory.restartChangedSource(runs.root(fixture.lease().projectHandle(),true),
            fixture.lease(),fixture.entry(),fixture.admitted(),reader))).hasFieldOrPropertyWithValue("code","NAS_INITIALIZATION_LEASE_LOST");
        assertThat(inventoryState(fixture.lease().runHandle())).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT row_version FROM data_nas_initialization_runs WHERE run_handle=?",Long.class,fixture.lease().runHandle())).isZero();
    }

    private static java.util.Map<String,Object> inventoryState(String run) {
        return jdbc.queryForMap("SELECT scan_epoch,page_sequence,restart_count,inventory_pass,HEX(checkpoint_payload) AS payload,checkpoint_digest,inventory_digest,last_failure_code,retry_after FROM data_nas_intake_inventory WHERE run_handle=?",run);
    }

    private record Fixture(long id,NasInitializationLease lease,NasIntakeInventoryRepository.WorkEntry entry,
        PinnedDirectoryPort.AdmittedRoot admitted) {}
    static long nextId=9_600_000;
    private static Fixture fixture() {
        long id=nextId+=10;String run="nsr_"+UUID.randomUUID(),project="nsp_"+UUID.randomUUID(),root=NasInitializationApplicationService.digest("refresh-root:"+id),hash="b".repeat(64);
        String path=NasInitializationApplicationService.digest("sample.txt"),token="isolated-source-refresh-token";
        jdbc.update("INSERT INTO core_projects(id,code,name,industry_type) VALUES (?,?,'Source refresh fixture','TEST')",id,"REFRESH-"+id);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(id,project_id,nas_path) VALUES (?,?,?)",id,id,"/isolated/authority/project-"+id);
        jdbc.update("INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,checksum,storage_uri,storage_provider) VALUES (?,?,UUID(),'sample.txt','DOCUMENT',4,?,'nas:///isolated/fixture','NAS')",id,id,hash);
        jdbc.update("INSERT INTO data_nas_initialization_roots(project_id,project_handle,mapping_id,mapping_path_digest,root_identity_digest,rule_version,latest_generation) VALUES (?,?,?,?,?,'test',1)",id,project,id,NasInitializationApplicationService.digest("/isolated/authority/project-"+id),root);
        jdbc.update("INSERT INTO data_nas_initialization_runs(run_handle,project_id,generation,mode,status,phase,root_identity_digest,rule_version,idempotency_digest,request_digest,requested_by,observed_count,eligible_count,objectified_count,verified_count,observed_bytes,verified_bytes,inventory_complete,total_file_count,total_size_bytes,lease_epoch,lease_token_digest,lease_expires_at,worker_handle) "
            +"VALUES (?,?,1,'INITIALIZE','RUNNING','OBJECTIFY',?,'test',?,?,1,2,2,1,1,8,4,1,2,8,1,?,TIMESTAMPADD(MINUTE,2,CURRENT_TIMESTAMP(6)),'isolated-worker')",run,id,root,path,hash,NasInitializationApplicationService.digest(token));
        jdbc.update("INSERT INTO data_nas_intake_inventory(run_handle,checkpoint_payload,checkpoint_digest,inventory_pass,inventory_digest) VALUES (?,X'00',?,'COMPLETE',?)",run,path,hash);
        jdbc.update("INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_sequence,path_digest,relative_path,entry_kind,size_bytes,modified_epoch_second,modified_nano,source_identity,publication_state,file_id) VALUES (?,1,1,?,'sample.txt','FILE',4,1,0,?,'WAITING',?)",run,path,root,id);
        jdbc.update("INSERT INTO data_nas_intake_entries(run_handle,scan_epoch,entry_sequence,path_digest,relative_path,entry_kind,size_bytes,modified_epoch_second,modified_nano,source_identity,publication_state,file_id) VALUES (?,1,2,?,'published.txt','FILE',4,1,0,?,'VERIFIED',?)",run,NasInitializationApplicationService.digest("published.txt"),root,id);
        var lease=new NasInitializationLease(project,run,1,1,0,token);
        var admitted=new PinnedDirectoryPort.AdmittedRoot(run+":1:1",Path.of("/isolated/authority"),Path.of("/isolated/authority/project-"+id),root,root,"fixture","fixture");
        return new Fixture(id,lease,new NasIntakeInventoryRepository.WorkEntry(run,1,path,"sample.txt","FILE",4,Instant.ofEpochSecond(1),root,id,0),admitted);
    }
}
