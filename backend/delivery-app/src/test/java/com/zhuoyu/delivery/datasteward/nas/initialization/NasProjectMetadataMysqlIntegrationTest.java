package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.core.auth.application.*;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.metadata.*;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.*;
import com.zhuoyu.delivery.datasteward.storage.*;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.contract.nas.*;
import java.nio.file.*;
import java.math.BigDecimal;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.jdbc.datasource.*;

/** Real disposable MySQL + native helper/temporary filesystem; provisioning/storage remain isolated collaborators. */
@EnabledIfEnvironmentVariable(named="NAS_P2_MYSQL_URL",matches=".+")
class NasProjectMetadataMysqlIntegrationTest {
    static JdbcTemplate admin,jdbc;
    static DriverManagerDataSource source;
    static String schema;
    @TempDir Path temporary;
    final FileWorkGate gate=new FileWorkGate(FileWorkGate.Mode.OPEN);
    final ObjectMapper mapper=new ObjectMapper();
    @BeforeAll static void database() {
        String url=System.getenv("NAS_P2_MYSQL_URL");
        if(!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?") || url.startsWith("jdbc:mysql://127.0.0.1:3306/"))throw new IllegalStateException("Isolated MySQL required");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"root",""));
        schema="nas_metadata_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");jdbc=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("117").load().migrate();
    }
    @AfterAll static void cleanup(){if(admin!=null&&schema!=null)admin.execute("DROP DATABASE `"+schema+"`");}
    @AfterEach void cancelOwnFixtureRuns(){jdbc.update("UPDATE data_nas_initialization_runs SET status='CANCELLED',lease_token_digest=NULL,lease_expires_at=NULL,worker_handle=NULL WHERE status IN ('QUEUED','RUNNING')");}

    @Test void freezesCreationAndReplaysNormalizedAttributesWithoutDuplicateProject() throws Exception {
        try(var h=harness()) {
            var request=request(NasProjectCreationKind.EXISTING_FOLDER," Display name ",new BigDecimal("12.0"));
            var run=h.service.initialize(1,h.candidate,"metadata-normalized",request);
            byte[] before=jdbc.queryForObject("SELECT document_payload FROM data_nas_project_metadata_intents WHERE project_id=?",byte[].class,project(run));
            var repeat=h.service.initialize(1,h.candidate,"metadata-normalized",request(NasProjectCreationKind.EXISTING_FOLDER,"Display name",new BigDecimal("12.00")));
            assertThat(repeat.runHandle()).isEqualTo(run.runHandle());verify(h.provisioner,times(1)).create(anyLong(),anyString(),anyString(),isNull());
            assertThat(jdbc.queryForObject("SELECT document_payload FROM data_nas_project_metadata_intents WHERE project_id=?",byte[].class,project(run))).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT name FROM core_projects WHERE id=?",String.class,project(run))).isEqualTo("Display name");
            assertThatThrownBy(()->h.service.initialize(1,h.candidate,"metadata-normalized",request(NasProjectCreationKind.EXISTING_FOLDER,"Different",new BigDecimal("12"))))
                .hasFieldOrPropertyWithValue("code","NAS_INITIALIZATION_IDEMPOTENCY_CONFLICT");
            assertThat(Files.exists(h.directory.resolve(ProjectMetadataDocument.FILE_NAME))).isFalse();
        }
    }
    @Test void emptyModeRejectsAnyExistingEntryBeforeSqlCreation() throws Exception {
        try(var h=harness()) {
            Files.writeString(h.directory.resolve(".hidden"),"business content");
            int before=jdbc.queryForObject("SELECT COUNT(*) FROM core_projects",Integer.class);
            assertThatThrownBy(()->h.service.initialize(1,h.candidate,"metadata-nonempty",request(NasProjectCreationKind.EMPTY_FOLDER,null,null)))
                .hasFieldOrPropertyWithValue("code","NAS_METADATA_DIRECTORY_NOT_EMPTY");
            verifyNoInteractions(h.provisioner);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_projects",Integer.class)).isEqualTo(before);
        }
    }
    @Test void sqlIntentFailureRollsBackProjectMappingAndAdmissionWithoutNasWrite() throws Exception {
        try(var h=harness()) {
            int before=jdbc.queryForObject("SELECT COUNT(*) FROM core_projects",Integer.class);
            jdbc.execute("CREATE TRIGGER metadata_fail BEFORE INSERT ON data_nas_project_metadata_intents FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated metadata failure'");
            try{assertThatThrownBy(()->h.service.initialize(1,h.candidate,"metadata-rollback",request(NasProjectCreationKind.EMPTY_FOLDER,null,null))).hasMessageContaining("isolated metadata failure");}
            finally{jdbc.execute("DROP TRIGGER metadata_fail");}
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_projects",Integer.class)).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT admitted_project_id FROM data_nas_root_discoveries WHERE candidate_handle=?",Long.class,h.candidate)).isNull();
            try(var files=Files.list(h.directory)){assertThat(files.toList()).isEmpty();}
        }
    }
    @Test void workerCreatesFrozenDocumentAndExcludesItButKeepsBusinessNames() throws Exception {
        try(var h=harness()) {
            var run=h.service.initialize(1,h.candidate,"metadata-worker",request(NasProjectCreationKind.EXISTING_FOLDER,null,null));
            Files.createDirectory(h.directory.resolve("nested"));Files.writeString(h.directory.resolve("nested/项目属性.json"),"business");
            assertThat(h.processor.runOne("metadata-worker")).isTrue();
            assertThat(jdbc.queryForObject("SELECT state FROM data_nas_project_metadata_intents WHERE project_id=?",String.class,project(run))).isEqualTo("VERIFIED");
            var payload=jdbc.queryForObject("SELECT document_payload FROM data_nas_project_metadata_intents WHERE project_id=?",byte[].class,project(run));
            assertThat(Files.readAllBytes(h.directory.resolve(ProjectMetadataDocument.FILE_NAME))).isEqualTo(payload);
            assertThat(jdbc.queryForObject("SELECT exclusion_reason FROM data_nas_intake_entries WHERE run_handle=? AND relative_path='项目属性.json'",String.class,run.runHandle())).isEqualTo("PROJECT_SYSTEM_DOCUMENT");
            assertThat(jdbc.queryForObject("SELECT exclusion_reason FROM data_nas_intake_entries WHERE run_handle=? AND relative_path='nested/项目属性.json'",String.class,run.runHandle())).isNull();
            assertThat(jdbc.queryForObject("SELECT profile_source FROM core_project_business_profiles WHERE project_id=?",String.class,project(run))).isEqualTo("NAS");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=?",Integer.class,project(run))).isZero();
        }
    }
    @Test void sameNameForeignContentIsPreservedAndFailureIsDurable() throws Exception {
        try(var h=harness()) {
            Files.writeString(h.directory.resolve(ProjectMetadataDocument.FILE_NAME),"foreign document");
            var run=h.service.initialize(1,h.candidate,"metadata-conflict",request(NasProjectCreationKind.EXISTING_FOLDER,null,null));
            assertThat(h.processor.runOne("metadata-conflict")).isTrue();
            assertThat(Files.readString(h.directory.resolve(ProjectMetadataDocument.FILE_NAME))).isEqualTo("foreign document");
            assertThat(jdbc.queryForObject("SELECT failure_code FROM data_nas_project_metadata_intents WHERE project_id=?",String.class,project(run))).isEqualTo("NAS_METADATA_EXISTING_CONTENT_CONFLICT");
            assertThat(jdbc.queryForObject("SELECT status FROM data_nas_initialization_runs WHERE run_handle=?",String.class,run.runHandle())).isEqualTo("FAILED");
        }
    }
    @Test void revokedLeaseCannotStartMetadataIo() throws Exception {
        try(var h=harness()) {
            var run=h.service.initialize(1,h.candidate,"metadata-stale",request(NasProjectCreationKind.EMPTY_FOLDER,null,null));
            var lease=h.init.claim(1,run.projectHandle(),run.runHandle(),run.rowVersion(),"stale-worker",60);
            var admitted=h.scanner.admitWorkerRoot(h.directory,jdbc.queryForObject("SELECT root_identity_digest FROM data_nas_initialization_roots WHERE project_id=?",String.class,project(run)),run.runHandle());
            h.init.pause(1,run.projectHandle(),run.runHandle(),lease.rowVersion());
            assertThatThrownBy(()->h.processor.prepareMetadata(lease,admitted,project(run))).hasFieldOrPropertyWithValue("code","NAS_INITIALIZATION_LEASE_LOST");
            assertThat(Files.exists(h.directory.resolve(ProjectMetadataDocument.FILE_NAME))).isFalse();
        }
    }
    @Test void completedFileSurvivesSqlAckFailureAndSameIntentRetryRecovers() throws Exception {
        try(var h=harness()) {
            var run=h.service.initialize(1,h.candidate,"metadata-lost-ack",request(NasProjectCreationKind.EMPTY_FOLDER,null,null));
            var lease=h.init.claim(1,run.projectHandle(),run.runHandle(),run.rowVersion(),"ack-worker",60);
            long project=project(run);
            var admitted=h.scanner.admitWorkerRoot(h.directory,jdbc.queryForObject("SELECT root_identity_digest FROM data_nas_initialization_roots WHERE project_id=?",String.class,project),run.runHandle());
            jdbc.execute("CREATE TRIGGER metadata_ack_fail BEFORE UPDATE ON data_nas_project_metadata_intents FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated receipt failure'");
            try{assertThatThrownBy(()->h.processor.prepareMetadata(lease,admitted,project)).hasMessageContaining("isolated receipt failure");}
            finally{jdbc.execute("DROP TRIGGER metadata_ack_fail");}
            Path file=h.directory.resolve(ProjectMetadataDocument.FILE_NAME);
            Object identity=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class).fileKey();
            byte[] frozen=Files.readAllBytes(file);
            assertThat(jdbc.queryForObject("SELECT state FROM data_nas_project_metadata_intents WHERE project_id=?",String.class,project)).isEqualTo("PENDING");
            h.processor.prepareMetadata(lease,admitted,project);
            assertThat(Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class).fileKey()).isEqualTo(identity);
            assertThat(Files.readAllBytes(file)).isEqualTo(frozen);
            assertThat(jdbc.queryForObject("SELECT state FROM data_nas_project_metadata_intents WHERE project_id=?",String.class,project)).isEqualTo("VERIFIED");
        }
    }
    private long project(NasInitializationRun run){return jdbc.queryForObject("SELECT project_id FROM data_nas_initialization_runs WHERE run_handle=?",Long.class,run.runHandle());}
    private NasInitializationStartRequest request(NasProjectCreationKind kind,String name,BigDecimal progress){return new NasInitializationStartRequest(0L,0L,NasInitializationMode.INITIALIZE,true,null,kind,new NasProjectAttributes(name,progress,null,null,null,null,null));}
    private String sha(Path path)throws Exception{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));}
    private Path helper(String name)throws Exception{
        Path parent=Path.of("").toAbsolutePath();
        for(int i=0;i<5&&parent!=null;i++,parent=parent.getParent()){Path path=parent.resolve("scripts/ops/native/"+name);if(Files.isRegularFile(path))return path.toRealPath();}
        throw new IllegalStateException("Native helper missing");
    }
    private Harness harness()throws Exception{
        Path authority=Files.createDirectory(temporary.resolve("authority")).toRealPath();Path directory=Files.createDirectory(authority.resolve("project"));
        var store=Files.getFileStore(authority);var scanner=new NasProjectRootScanner(new NioNasRootFileSystem(),true,authority.toString(),store.name(),store.type(),5000,gate);
        var named=new NamedParameterJdbcTemplate(source);var locks=new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        var roles=new SystemRoleApplicationService(new SystemRoleRepository(named),mock(UnifiedSessionRevocationService.class),locks);
        var audit=new AuditLogApplicationService(new AuditLogRepository(named),mapper);var manager=new DataSourceTransactionManager(source);
        var runs=new NasInitializationRepository(named);var mappings=new AssetPathMappingRepository(named);
        var init=new NasInitializationApplicationService(runs,roles,locks,audit,manager,mappings,true);
        var provisioner=mock(NasProjectProvisioningPort.class);
        when(provisioner.create(anyLong(),anyString(),anyString(),isNull())).thenAnswer(call->{
            String code="META-"+UUID.randomUUID();jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,?,'TEST')",code,call.getArgument(1,String.class));
            long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
            jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,provider_code,nas_path,match_strategy) VALUES (?,'NAS',?,'PREFIX')",project,directory.toString());
            return new NasProjectProvisioningPort.PreparedProject(project,jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project));
        });
        var metadata=new ProjectMetadataIntentRepository(named,mapper);Path python=Path.of("/usr/bin/python3").toRealPath();
        Path directoryHelper=helper("nas-project-inventory.py"),metadataHelper=helper("nas-project-metadata.py");
        var boundary=new ProjectMetadataBoundary(mapper,gate,directoryHelper.toString(),sha(directoryHelper),metadataHelper.toString(),sha(metadataHelper),python.toString(),sha(python),5000);
        var service=new NasRootAdmissionService(scanner,new NasRootAdmissionRepository(named),roles,audit,manager,init,provisioner,true);service.configureMetadata(metadata,boundary);
        var reader=new ResumableNasInventoryReader(new PythonPinnedDirectoryPort(mapper,directoryHelper,sha(directoryHelper),python,sha(python),java.time.Duration.ofSeconds(5),gate),ResumableNasInventoryReader.Limits.defaults());
        var processor=new NasProjectIntakeProcessor(init,runs,new NasIntakeInventoryRepository(named,runs),mappings,scanner,reader,mock(NasIntakeCanonicalPublisher.class),mock(NasGenerationContentSafetyVerifier.class),mock(StorageMigrationApplicationService.class),mock(StorageService.class),mapper,temporary,100,gate);
        processor.configureMetadata(metadata,boundary);
        return new Harness(directory,scanner,service,init,provisioner,processor,service.discover(1).projects().getFirst().candidateHandle());
    }
    private record Harness(Path directory,NasProjectRootScanner scanner,NasRootAdmissionService service,NasInitializationApplicationService init,
        NasProjectProvisioningPort provisioner,NasProjectIntakeProcessor processor,String candidate)implements AutoCloseable{public void close(){scanner.close();}}
}
