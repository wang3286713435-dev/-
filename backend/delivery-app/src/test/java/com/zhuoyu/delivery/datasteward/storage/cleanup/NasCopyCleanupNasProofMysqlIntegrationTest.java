package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.Proof;
import java.sql.Connection;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Real InnoDB locks and FK behavior; NAS content verification is mocked, no NAS or MinIO IO. */
@EnabledIfEnvironmentVariable(named="NAS_COPY_MYSQL_URL",matches=".+")
class NasCopyCleanupNasProofMysqlIntegrationTest {
    static JdbcTemplate admin,jdbc;
    static DriverManagerDataSource source;
    static String schema,url;
    static final String HASH="a".repeat(64);
    long project,file,mapping,binding,retired,otherFile;
    TransactionTemplate transaction;
    NasCopyCleanupNasProofService service;
    VerifiedContent content;

    @BeforeAll static void database() {
        url=System.getenv("NAS_COPY_MYSQL_URL");
        if(!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?") || url.startsWith("jdbc:mysql://127.0.0.1:3306/"))
            throw new IllegalStateException("Owned disposable loopback MySQL required");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"root",""));
        assertThat(admin.queryForObject("SELECT VERSION()",String.class)).startsWith("8.");
        schema="nas_proof_race_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");
        jdbc=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("114").load().migrate();
        jdbc.execute("CREATE TABLE proof_race_intents(id BIGINT PRIMARY KEY) ENGINE=InnoDB");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_file_source_bindings' AND COLUMN_NAME='file_id' AND REFERENCED_TABLE_NAME='data_file_resources'",Long.class)).isEqualTo(1);
    }
    @AfterAll static void cleanup() {if(admin!=null&&schema!=null)admin.execute("DROP DATABASE `"+schema+"`");}

    @BeforeEach void fixture() {
        String code="PROOF-"+UUID.randomUUID();
        jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Proof race','TEST')",code);
        project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')",project,"/isolated/proof/"+code);
        mapping=jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
        file=newFile();otherFile=newFile();binding=newBinding(file,0,false);retired=newBinding(file,999,true);
        transaction=tx(source);
        var verifier=mock(NasGenerationContentSafetyVerifier.class);content=mock(VerifiedContent.class);var proof=mock(Proof.class);
        when(verifier.prepareForIntake(project,file)).thenReturn(content);when(content.proof()).thenReturn(proof);
        when(proof.sourceBindingId()).thenReturn(binding);when(proof.sourceRowVersion()).thenReturn(5L);
        when(proof.sizeBytes()).thenReturn(100L);when(proof.sourceMtimeMillis()).thenReturn(123456L);
        when(proof.checksum()).thenReturn(HASH);when(proof.observedAt()).thenReturn(Instant.parse("2026-11-03T00:00:00Z"));
        service=new NasCopyCleanupNasProofService(new NamedParameterJdbcTemplate(source),verifier);
    }
    static TransactionTemplate tx(DriverManagerDataSource ds) {
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);return tx;
    }
    long newFile() {
        String asset=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO data_file_resources(project_id,asset_uuid,original_name,file_kind,size_bytes,storage_uri,checksum) VALUES (?,?,'proof.bin','OTHER',100,?,?)",project,asset,"fixture://"+asset,HASH);
        return jdbc.queryForObject("SELECT id FROM data_file_resources WHERE asset_uuid=?",Long.class,asset);
    }
    long newBinding(long target,long token,boolean isRetired) {
        String asset=UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO data_file_source_bindings(file_id,asset_uuid,project_id,mapping_id,source_locator,source_path_digest,
              source_state,authority_mode,content_state,stable_observation_count,row_version,size_bytes,source_mtime_millis,deleted,delete_token)
            VALUES (?,?,?,?,?,SHA2(?,256),?,'NAS_SOURCE','IN_SYNC',2,5,100,123456,?,?)
            """,target,asset,project,mapping,"/isolated/proof/"+asset,asset,isRetired?"RETIRED":"SOURCE_ACTIVE",isRetired?1:0,token);
        return jdbc.queryForObject("SELECT id FROM data_file_source_bindings WHERE asset_uuid=?",Long.class,asset);
    }
    NasCopyCleanupNasProofService.VerifiedNasProof proof() {return service.prove(project,file,binding,5,100,123456,HASH);}

    @ParameterizedTest
    @ValueSource(strings={"PROJECT","FILE","MAPPING","SOURCE","RETIRED"})
    void lockedSnapshotRowsCannotChangeUntilCommit(String target) throws Exception {
        String sql=switch(target) {
            case "PROJECT" -> "UPDATE core_projects SET status='ARCHIVED' WHERE id="+project;
            case "FILE" -> "UPDATE data_file_resources SET checksum='changed' WHERE id="+file;
            case "MAPPING" -> "UPDATE data_asset_project_path_mappings SET nas_path='/changed' WHERE id="+mapping;
            case "SOURCE" -> "UPDATE data_file_source_bindings SET row_version=6 WHERE id="+binding;
            default -> "UPDATE data_file_source_bindings SET deleted=0,source_state='SOURCE_ACTIVE' WHERE id="+retired;
        };
        String table=switch(target){case "PROJECT"->"core_projects";case "FILE"->"data_file_resources";case "MAPPING"->"data_asset_project_path_mappings";default->"data_file_source_bindings";};
        blockedUntilCommit(sql,table);
    }

    @Test void newNonzeroTokenSourceWaitsOnTheFileForeignKey() throws Exception {
        String asset=UUID.randomUUID().toString();
        String sql="INSERT INTO data_file_source_bindings(file_id,asset_uuid,project_id,mapping_id,source_locator,source_path_digest,delete_token) VALUES ("
            +file+",'"+asset+"',"+project+","+mapping+",'/new',SHA2('"+asset+"',256),9876)";
        blockedUntilCommit(sql,"data_file_resources");
    }
    @Test void movingAnExistingSourceIntoTheTargetWaitsOnTheFileForeignKey() throws Exception {
        long moved=newBinding(otherFile,888,true);
        blockedUntilCommit("UPDATE data_file_source_bindings SET file_id="+file+" WHERE id="+moved,"data_file_resources");
    }

    void blockedUntilCommit(String sql,String table) throws Exception {
        try(var proof=proof();var competitor=source.getConnection();var executor=Executors.newSingleThreadExecutor()) {
            long connectionId=connectionId(competitor);
            try(var st=competitor.createStatement()){st.execute("SET SESSION innodb_lock_wait_timeout=5");}
            clearInvocations(content);
            var future=new java.util.concurrent.atomic.AtomicReference<Future<Integer>>();
            transaction.executeWithoutResult(status->{
                proof.requireDatabaseSnapshotCurrent();
                future.set(executor.submit(()->{try(var statement=competitor.createStatement()){return statement.executeUpdate(sql);}}));
                awaitLockWait(connectionId,table);
                assertThat(future.get().isDone()).isFalse();
                jdbc.update("INSERT INTO proof_race_intents VALUES (?)",file);
                verifyNoInteractions(content);
            });
            assertThat(future.get().get(8,TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM proof_race_intents WHERE id=?",Long.class,file)).isEqualTo(1);
        }
    }

    @Test void anotherDataSourceTransactionCannotAuthorizeAutocommitSnapshotLocks() throws Exception {
        var otherSource=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");
        try(var proof=proof()) {
            clearInvocations(content);
            tx(otherSource).executeWithoutResult(status->assertThatThrownBy(proof::requireDatabaseSnapshotCurrent)
                .hasFieldOrPropertyWithValue("code","NAS_COPY_SOURCE_PROOF_TRANSACTION_REQUIRED"));
            verify(content,times(1)).close();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM proof_race_intents WHERE id=?",Long.class,file)).isZero();
        }
    }

    @Test void synchronizationOnlyConnectionCannotPretendToBeAnOwnedTransaction() throws Exception {
        var otherSource=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");
        try(var proof=proof()) {
            tx(otherSource).executeWithoutResult(status->{
                var synchronizedConnection=DataSourceUtils.getConnection(source);
                try {
                    synchronizedConnection.setAutoCommit(false);
                    synchronizedConnection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                    assertThatThrownBy(proof::requireDatabaseSnapshotCurrent)
                        .hasFieldOrPropertyWithValue("code","NAS_COPY_SOURCE_PROOF_TRANSACTION_REQUIRED");
                } catch(java.sql.SQLException failure){throw new AssertionError(failure);}
                finally {DataSourceUtils.releaseConnection(synchronizedConnection,source);}
            });
            verify(content,times(1)).close();
        }
    }

    @Test void sourceFirstDeadlockAbortsTheProofTransactionAndLeavesNoIntent() throws Exception {
        long deadlocksBefore=deadlockCount();
        try(var proof=proof();var competitor=source.getConnection();var executor=Executors.newSingleThreadExecutor()) {
            competitor.setAutoCommit(false);competitor.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            try(var st=competitor.createStatement()) {
                st.executeUpdate("UPDATE data_file_source_bindings SET row_version=6 WHERE id="+binding);
                // Give the competing transaction more undo work so InnoDB selects the read-only proof as victim.
                for(int i=0;i<32;i++)st.executeUpdate("INSERT INTO proof_race_intents VALUES ("+(-file*100-i)+")");
            }
            var ownerId=new CompletableFuture<Long>();
            Future<Throwable> result=executor.submit(()->{
                try {transaction.executeWithoutResult(status->{
                    ownerId.complete(jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class));
                    proof.requireDatabaseSnapshotCurrent();
                    jdbc.update("INSERT INTO proof_race_intents VALUES (?)",file);
                });return null;} catch(Throwable failure){return failure;}
            });
            awaitLockWait(ownerId.get(5,TimeUnit.SECONDS),"data_file_source_bindings");
            try(var st=competitor.createStatement()){st.executeUpdate("UPDATE data_file_resources SET checksum='changed' WHERE id="+file);}
            competitor.commit();
            assertThat(deadlockCount()).isEqualTo(deadlocksBefore+1);
            assertThat(result.get(8,TimeUnit.SECONDS)).hasFieldOrPropertyWithValue("code","NAS_COPY_SOURCE_PROOF_UNAVAILABLE");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM proof_race_intents WHERE id=?",Long.class,file)).isZero();
            assertThatThrownBy(proof::requireCurrentSource).hasFieldOrPropertyWithValue("code","NAS_COPY_SOURCE_CHANGED");
            verify(content,times(1)).close();
        }
    }

    static long deadlockCount() {
        return admin.queryForObject("SELECT COUNT FROM information_schema.INNODB_METRICS WHERE NAME='lock_deadlocks' AND STATUS='enabled'",Long.class);
    }
    static long connectionId(Connection connection) throws Exception {
        try(var st=connection.createStatement();var rs=st.executeQuery("SELECT CONNECTION_ID()")){rs.next();return rs.getLong(1);}
    }
    static void awaitLockWait(long connectionId,String table) {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
        while(System.nanoTime()<deadline) {
            Long count=admin.queryForObject("""
                SELECT COUNT(*) FROM performance_schema.data_lock_waits wait_state
                JOIN performance_schema.data_locks request_lock ON request_lock.ENGINE_LOCK_ID=wait_state.REQUESTING_ENGINE_LOCK_ID
                JOIN performance_schema.threads thread_state ON thread_state.THREAD_ID=wait_state.REQUESTING_THREAD_ID
                WHERE thread_state.PROCESSLIST_ID=? AND request_lock.OBJECT_SCHEMA=? AND request_lock.OBJECT_NAME=?
                """,Long.class,connectionId,schema,table);
            if(count!=null&&count>0)return;
            try{Thread.sleep(20);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
        }
        throw new AssertionError("No observed InnoDB wait on "+table+" for connection "+connectionId);
    }
}
