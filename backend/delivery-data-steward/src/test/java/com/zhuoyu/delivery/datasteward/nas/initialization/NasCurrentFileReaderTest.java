package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class NasCurrentFileReaderTest {
    @TempDir Path local;
    JdbcTemplate sql;
    Path project,file;
    NasProjectRootScanner roots;
    NasCurrentFileReader reader;
    FieldUploadScannerProperties settings;
    FileWorkGate gate;
    byte[] bytes="中文文档内容".getBytes(StandardCharsets.UTF_8);
    @BeforeEach void setup() throws Exception {
        Path authority=Files.createDirectory(local.toRealPath().resolve("source"));
        project=Files.createDirectory(authority.resolve("任意项目"));
        file=Files.write(project.resolve("校验文件.txt"), bytes);
        var store=Files.getFileStore(authority);
        gate=new FileWorkGate(FileWorkGate.Mode.OPEN);
        roots=new NasProjectRootScanner(new NioNasRootFileSystem(),true,authority.toString(),store.name(),store.type(),5000,gate);
        String rootId=roots.scan().roots().getFirst().identityDigest();
        String nodeId=sha(("nas-intake-node-v1\0"+rootId+"\0"+Files.getAttribute(file,"unix:dev")+"\0"+Files.getAttribute(file,"unix:ino")).getBytes(StandardCharsets.UTF_8));
        Instant time=Files.getLastModifiedTime(file).toInstant();
        var ds=new JdbcDataSource(); ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        sql=new JdbcTemplate(ds);
        sql.execute("CREATE TABLE core_projects(id BIGINT,deleted INT,status VARCHAR)");
        sql.execute("CREATE TABLE data_nas_initialization_roots(project_id BIGINT,mapping_id BIGINT,mapping_path_digest VARCHAR,root_identity_digest VARCHAR,latest_generation BIGINT)");
        sql.execute("CREATE TABLE data_asset_project_path_mappings(id BIGINT,project_id BIGINT,nas_path VARCHAR,deleted INT,enabled INT,provider_code VARCHAR)");
        sql.execute("CREATE TABLE data_nas_initialization_runs(run_handle VARCHAR,project_id BIGINT,generation BIGINT,root_identity_digest VARCHAR)");
        sql.execute("CREATE TABLE data_nas_intake_inventory(run_handle VARCHAR,scan_epoch BIGINT,inventory_pass VARCHAR)");
        sql.execute("CREATE TABLE data_nas_intake_entries(file_id BIGINT,run_handle VARCHAR,scan_epoch BIGINT,entry_kind VARCHAR,exclusion_reason VARCHAR,publication_state VARCHAR,failure_code VARCHAR,source_identity VARCHAR,relative_path VARCHAR,size_bytes BIGINT,modified_epoch_second BIGINT,modified_nano INT)");
        sql.execute("CREATE TABLE data_file_resources(id BIGINT,asset_uuid VARCHAR,project_id BIGINT,original_name VARCHAR,source_type VARCHAR,source_state VARCHAR,current_revision_id BIGINT,logical_quarantine_record_id BIGINT,deleted INT,process_status VARCHAR,review_status VARCHAR,checksum VARCHAR)");
        sql.execute("CREATE TABLE data_file_source_bindings(id BIGINT,file_id BIGINT,project_id BIGINT,asset_uuid VARCHAR,mapping_id BIGINT,source_provider VARCHAR,source_locator VARCHAR,source_file_key_digest VARCHAR,source_state VARCHAR,authority_mode VARCHAR,content_state VARCHAR,stable_observation_count INT,source_mtime_millis BIGINT,size_bytes BIGINT,deleted INT,delete_token BIGINT,row_version BIGINT)");
        sql.update("INSERT INTO core_projects VALUES(42,0,'ACTIVE')");
        sql.update("INSERT INTO data_nas_initialization_roots VALUES(42,6,?,?,1)",NasInitializationApplicationService.digest(project.toString()),rootId);
        sql.update("INSERT INTO data_asset_project_path_mappings VALUES(6,42,?,0,1,'NAS')",project.toString());
        sql.update("INSERT INTO data_nas_initialization_runs VALUES('run',42,1,?)",rootId);
        sql.update("INSERT INTO data_nas_intake_inventory VALUES('run',3,'COMPLETE')");
        sql.update("INSERT INTO data_nas_intake_entries VALUES(10,'run',3,'FILE',NULL,'REGISTERED',NULL,?,?,?,?,?)",nodeId,file.getFileName().toString(),bytes.length,time.getEpochSecond(),time.getNano());
        sql.update("INSERT INTO data_file_resources VALUES(10,'uuid',42,?,'NAS','SOURCE_ACTIVE',NULL,NULL,0,'CONTENT_VERIFICATION_PENDING','APPROVED',NULL)",file.getFileName().toString());
        sql.update("INSERT INTO data_file_source_bindings VALUES(31,10,42,'uuid',6,'NAS',?,?,'SOURCE_ACTIVE','NAS_SOURCE','NEW_CONTENT_READY',2,?,?,0,0,4)",file.toString(),nodeId,time.toEpochMilli(),bytes.length);
        Path helper=Path.of("../../scripts/ops/native/nas-objectification-pinned-read.py").toRealPath(),python=Path.of("/usr/bin/python3").toRealPath();
        settings=new FieldUploadScannerProperties(); settings.setTemporaryDirectory(local.resolve("replay"));
        var jdbc=new NamedParameterJdbcTemplate(ds);
        var verifier=new NasGenerationContentSafetyVerifier(jdbc,mock(FieldContentSafetyScanner.class),settings,new ObjectMapper(),helper.toString(),
            sha(Files.readAllBytes(helper)),python.toString(),sha(Files.readAllBytes(python)),"",true);
        reader=new NasCurrentFileReader(jdbc,roots,verifier,settings,gate);
    }
    @AfterEach void close() { if(roots!=null) roots.close(); }
    @Test void immutableAuthorizedSnapshotHasMatchingHashAndNoObjectOrLeftoverCopy() throws Exception {
        try(var snapshot=reader.prepare(42,10,()->{}); var source=snapshot.openStream()) {
            assertThat(snapshot.fileName()).isEqualTo("校验文件.txt");
            assertThat(snapshot.sha256()).isEqualTo(sha(bytes)); assertThat(source.readAllBytes()).isEqualTo(bytes);
            snapshot.requireCurrent(); assertThatThrownBy(snapshot::openStream).isInstanceOf(BusinessException.class);
        }
        assertThat(gate.snapshot().activeWork()).isZero();
        assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
        try(var paths=Files.list(local.resolve("replay"))) { assertThat(paths.count()).isZero(); }
    }
    @ParameterizedTest @ValueSource(strings={
        "UPDATE data_file_resources SET logical_quarantine_record_id=9",
        "UPDATE data_file_resources SET review_status='REJECTED'",
        "UPDATE data_file_resources SET current_revision_id=12",
        "UPDATE data_file_resources SET process_status='DELETE_REQUESTED'",
        "UPDATE data_nas_initialization_roots SET latest_generation=2",
        "UPDATE data_nas_intake_inventory SET scan_epoch=5",
        "UPDATE data_nas_intake_inventory SET inventory_pass='VERIFY'",
        "UPDATE data_file_source_bindings SET source_locator='/not/the/registered/file'",
        "UPDATE data_nas_intake_entries SET publication_state='SECURITY_BLOCKED'",
        "INSERT INTO data_nas_intake_entries SELECT file_id,'old',1,entry_kind,NULL,'FAILED','STORAGE_CONTENT_SAFETY_REJECTED',source_identity,relative_path,size_bytes,modified_epoch_second,modified_nano FROM data_nas_intake_entries"
    }) void restrictedOrStaleRegistrationFailsClosed(String change) {
        sql.execute(change);
        assertThatThrownBy(()->reader.prepare(42,10,()->{})).isInstanceOf(BusinessException.class);
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    @Test void privateReplayNeverWritesInsideSourceRootEvenThroughAlias() throws Exception {
        Path alias=local.resolve("alias");
        Files.createSymbolicLink(alias,project);
        settings.setTemporaryDirectory(alias.resolve("bad-cache"));
        assertThatThrownBy(()->reader.prepare(42,10,()->{})).isInstanceOfSatisfying(BusinessException.class,
            error->assertThat(error.getCode()).isEqualTo("NAS_SOURCE_TEMP_NOT_LOCAL"));
        assertThat(project.resolve("bad-cache")).doesNotExist();
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    @Test void largeSparseAttachmentDeliversFirstByteWithoutCreatingReplayAndReleasesOnClientCancel() throws Exception {
        // Expand locally as a sparse file (neither allocating its declared size nor transferring the whole source).
        long size=100L*1024*1024+1;
        try(var f=new java.io.RandomAccessFile(file.toFile(),"rw")) {f.setLength(size);}
        Instant changed=Files.getLastModifiedTime(file).toInstant();
        sql.update("UPDATE data_file_source_bindings SET size_bytes=?,source_mtime_millis=?",size,changed.toEpochMilli());
        sql.update("UPDATE data_nas_intake_entries SET size_bytes=?,modified_epoch_second=?,modified_nano=?",size,changed.getEpochSecond(),changed.getNano());
        var result=reader.prepareDownload(42,10,()->{});
        try {
            assertThat(result.sizeBytes()).isEqualTo(size);
            assertThat(result.sha256()).isNull(); assertThat(result.archiveOnly()).isTrue();
            assertThat(result.openStream().read()).isEqualTo(bytes[0]&255);
            assertThat(local.resolve("replay")).doesNotExist();
        } finally {
            // The native process may report intentional short transfer on disconnect.
            try {result.close();} catch(java.io.IOException cancelled) {assertThat(cancelled.getMessage()).isEqualTo("PINNED_SOURCE_READ_REJECTED");}
        }
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    @Test void replacementAfterPreparationDoesNotServeStaleSnapshot() throws Exception {
        try(var snapshot=reader.prepare(42,10,()->{})) {
            Files.move(file,file.resolveSibling("original"));
            Files.write(file,bytes);
            assertThatThrownBy(snapshot::openStream).isInstanceOf(BusinessException.class);
        }
    }
    @Test void noReadAcrossOpenTransactionAndNoCachedPermissionAfterRevocation() throws Exception {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {assertThatThrownBy(()->reader.prepare(42,10,()->{})).isInstanceOf(IllegalStateException.class);}
        finally {TransactionSynchronizationManager.setActualTransactionActive(false);}
        var active=new AtomicBoolean(true);
        try(var result=reader.prepareDownload(42,10,()->{if(!active.get()) throw new SecurityException();})) {
            active.set(false);
            assertThatThrownBy(result::openStream).isInstanceOf(SecurityException.class);
        }
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    private static String sha(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
}
