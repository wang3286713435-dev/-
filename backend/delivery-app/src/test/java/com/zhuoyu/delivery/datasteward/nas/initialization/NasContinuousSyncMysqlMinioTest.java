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
import com.zhuoyu.delivery.datasteward.asset.application.*;
import com.zhuoyu.delivery.datasteward.asset.repository.*;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeRepository;
import com.zhuoyu.delivery.datasteward.fieldupload.*;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.*;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.revision.*;
import com.zhuoyu.delivery.datasteward.storage.*;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus;
import io.minio.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicitly opt-in, private-container integration; never accepts default/live endpoints. */
@EnabledIfEnvironmentVariable(named="NAS_SYNC_FIXTURE",matches=".+")
class NasContinuousSyncMysqlMinioTest {
    static JdbcTemplate admin,jdbc;static com.zaxxer.hikari.HikariDataSource source;static String schema,bucket;static MinioClient minio;
    static final ObjectMapper mapper=new ObjectMapper();
    @TempDir Path temporary;
    @BeforeAll static void database() throws Exception {
        Path evidence=Path.of(System.getenv("NAS_SYNC_FIXTURE"));
        var manifest=mapper.readTree(evidence.resolve("fixture.json").toFile());
        if(!"nas-continuous-sync-20261105".equals(manifest.path("owner").asText()))throw new IllegalStateException("Wrong fixture owner");
        for(String kind:List.of("mysql","minio")) {
            var expected=manifest.path("containers").path(kind);
            var process=new ProcessBuilder("/Users/vc/.docker/bin/docker","inspect",expected.path("id").asText()).start();
            var actual=mapper.readTree(process.getInputStream()).get(0);
            if(process.waitFor()!=0 || !actual.path("Id").equals(expected.path("id"))
                || !actual.path("Image").equals(expected.path("image"))
                || !actual.path("Config").path("Labels").path("com.zhuoyu.owner").asText().equals(manifest.path("owner").asText())
                || !actual.path("NetworkSettings").path("Ports").equals(expected.path("ports")))throw new IllegalStateException("Fixture identity changed");
        }
        var secrets=mapper.readTree(evidence.resolve("private/credentials.json").toFile());
        var sqlPort=manifest.path("containers").path("mysql").path("ports").path("3306/tcp").get(0);
        var objectPort=manifest.path("containers").path("minio").path("ports").path("9000/tcp").get(0);
        if(!sqlPort.path("HostIp").asText().equals("127.0.0.1") || !objectPort.path("HostIp").asText().equals("127.0.0.1")
            || sqlPort.path("HostPort").asInt()==3306 || objectPort.path("HostPort").asInt()==9000)throw new IllegalStateException("Private ports required");
        String url="jdbc:mysql://127.0.0.1:"+sqlPort.path("HostPort").asText()+"/mysql?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC";
        String password=secrets.path("mysqlPassword").asText();
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"root",password));
        schema="nas_sync_"+UUID.randomUUID().toString().replace("-","");bucket="nas-sync-"+UUID.randomUUID();
        String endpoint="http://127.0.0.1:"+objectPort.path("HostPort").asText();
        minio=MinioClient.builder().endpoint(endpoint).credentials(secrets.path("minioAccess").asText(),secrets.path("minioSecret").asText()).build();
        minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source=new com.zaxxer.hikari.HikariDataSource();source.setJdbcUrl(url.replace("/mysql?","/"+schema+"?"));
        source.setUsername("root");source.setPassword(password);source.setMaximumPoolSize(4);source.setMinimumIdle(1);jdbc=new JdbcTemplate(source);
        Files.writeString(evidence.resolve("integration-target.json"),mapper.writeValueAsString(Map.of("schema",schema,"bucket",bucket,"endpoint",endpoint,
            "server",admin.queryForMap("SELECT @@server_uuid AS uuid,@@version AS version"))));
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("118").load().migrate();
    }
    @AfterAll static void cleanup() throws Exception {
        try {if(source!=null)source.close();if(admin!=null&&schema!=null)admin.execute("DROP DATABASE `"+schema+"`");}
        finally {if(minio!=null&&bucket!=null) {
            for(var item:minio.listObjects(ListObjectsArgs.builder().bucket(bucket).recursive(true).build()))
                minio.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(item.get().objectName()).build());
            minio.removeBucket(RemoveBucketArgs.builder().bucket(bucket).build());
        }}
    }
    @Test void completeWorkerSynchronizesChangesReusesUnchangedObjectsAndRecoversAfterUnavailableSource() throws Exception {
        var named=new NamedParameterJdbcTemplate(source);var manager=new DataSourceTransactionManager(source);
        var tx=new TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var locks=new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        var roles=new SystemRoleApplicationService(new SystemRoleRepository(named),mock(UnifiedSessionRevocationService.class),locks);
        var audit=new AuditLogApplicationService(new AuditLogRepository(named),mapper);
        var runs=new NasInitializationRepository(named);var mappings=new AssetPathMappingRepository(named);
        var init=new NasInitializationApplicationService(runs,roles,locks,audit,manager,mappings,true);
        var bindings=new DynamicNasSourceBindingService(named);var changes=new ProjectChangeRepository(named);
        var directories=new LogicalDirectoryRepository(named);var assets=new BimAssetRepository(named);
        var reconcile=new NasCompletedInventoryReconciler(named,bindings,changes);
        var publisher=new NasIntakeCanonicalPublisher(assets,bindings,directories,changes,reconcile);
        Path authority=Files.createDirectory(temporary.resolve("authority")).toRealPath();Path projectPath=Files.createDirectory(authority.resolve("Project"));
        Files.writeString(projectPath.resolve("current.txt"),"first version");Files.createDirectory(projectPath.resolve("empty"));
        var gate=new FileWorkGate(FileWorkGate.Mode.OPEN);var store=Files.getFileStore(authority);
        try(var scanner=new NasProjectRootScanner(new NioNasRootFileSystem(),true,authority.toString(),store.name(),store.type(),5000,gate)) {
            String code="SYNC-"+UUID.randomUUID();jdbc.update("INSERT INTO core_projects(code,name,industry_type) VALUES (?,'Sync isolated fixture','TEST')",code);
            long project=jdbc.queryForObject("SELECT id FROM core_projects WHERE code=?",Long.class,code);
            jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (1,?,1)",project);
            jdbc.update("INSERT INTO data_asset_project_path_mappings(project_id,nas_path) VALUES (?,?)",project,projectPath.toString());
            long mapping=jdbc.queryForObject("SELECT id FROM data_asset_project_path_mappings WHERE project_id=?",Long.class,project);
            tx.execute(ignored->directories.ensureLegacyNasWorkspace(project,"Sync isolated fixture",1L));
            var root=init.register(1,project,mapping,scanner.scan().roots().getFirst().identityDigest(),"sync-test-v1");
            var metadata = new com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataIntentRepository(named, mapper);
            var metadataValues = metadata.normalize("Sync isolated fixture", new com.zhuoyu.delivery.shared.contract.nas.NasProjectAttributes(
                "Sync isolated fixture", new java.math.BigDecimal("38"), new java.math.BigDecimal("10000"), "CNY", "组合验收甲方", null, null));
            String rootIdentity = scanner.scan().roots().getFirst().identityDigest();
            tx.executeWithoutResult(ignored -> metadata.freeze(1, project, rootIdentity, "combined-metadata-sync", com.zhuoyu.delivery.shared.contract.nas.NasProjectCreationKind.EXISTING_FOLDER, metadataValues));
            var initial=init.start(1,root.projectHandle(),0,"initial-sync-test","INITIALIZE");
            Path repository=Path.of(System.getenv("NAS_SYNC_REPOSITORY"));Path python=Path.of("/usr/bin/python3").toRealPath();
            Path helper=repository.resolve("scripts/ops/native/nas-project-inventory.py");
            var reader=new ResumableNasInventoryReader(new PythonPinnedDirectoryPort(mapper,helper,sha(helper),python,sha(python),Duration.ofSeconds(5),gate),ResumableNasInventoryReader.Limits.defaults());
            var properties=new StorageProperties();var objectConfig=new StorageProperties.ObjectStorageProvider();
            var evidence=Path.of(System.getenv("NAS_SYNC_FIXTURE"));var secrets=mapper.readTree(evidence.resolve("private/credentials.json").toFile());
            var target=mapper.readTree(evidence.resolve("integration-target.json").toFile());
            objectConfig.setEnabled(true);objectConfig.setEndpoint(target.path("endpoint").asText());objectConfig.setDefaultBucket(bucket);
            objectConfig.setAccessKey(secrets.path("minioAccess").asText());objectConfig.setSecretKey(secrets.path("minioSecret").asText());properties.setMinio(objectConfig);
            var storage=new StorageService(properties,named,manager);
            var fileService=mock(AssetApplicationService.class);
            when(fileService.getFileById(eq(1L),anyLong())).thenAnswer(call->assets.getFileByIdPlain(call.getArgument(1)).orElseThrow());
            var revisionRepo=new FileRevisionRepository(named);
            var projector=new ObjectifiedFileRevisionProjector(new FileRevisionApplicationService(revisionRepo,new RevisionObjectBindingService(revisionRepo,new RevisionObjectRepository(named))));
            var objects=new StorageMigrationApplicationService(named,fileService,storage,audit,manager,roles,projector);
            var scanProperties=new FieldUploadScannerProperties();scanProperties.setTemporaryDirectory(Files.createDirectory(temporary.resolve("content")));
            Path sourceHelper=repository.resolve("scripts/ops/native/nas-objectification-pinned-read.py");
            var safety=new NasGenerationContentSafetyVerifier(named,mock(FieldContentSafetyScanner.class),scanProperties,mapper,
                sourceHelper.toString(),sha(sourceHelper),python.toString(),sha(python),"",true);
            var processor=new NasProjectIntakeProcessor(init,runs,new NasIntakeInventoryRepository(named,runs),mappings,scanner,reader,publisher,safety,objects,storage,mapper,temporary.resolve("manifests"),100,gate);
            Path metadataHelper = repository.resolve("scripts/ops/native/nas-project-metadata.py");
            var metadataBoundary = new com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataBoundary(mapper, gate,
                helper.toString(), sha(helper), metadataHelper.toString(), sha(metadataHelper), python.toString(), sha(python), 5000);
            processor.configureMetadata(metadata, metadataBoundary);
            processor.configureContinuousSync(true);processor.configureSourceRefresh(true);
            finish(processor,project,initial.runHandle());
            assertThat(Files.readString(projectPath.resolve("项目属性.json"))).contains("组合验收甲方");
            assertThat(jdbc.queryForObject("SELECT state FROM data_nas_project_metadata_intents WHERE project_id=?", String.class, project)).isEqualTo("VERIFIED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_resources WHERE project_id=? AND original_name='项目属性.json'", Long.class, project)).isZero();
            long file=jdbc.queryForObject("SELECT id FROM data_file_resources WHERE project_id=? AND original_name='current.txt'",Long.class,project);
            assertThat(count("data_file_revisions",project)).isEqualTo(1);
            long originalObjects=jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects WHERE object_key NOT LIKE 'nas-directory-manifests/%'",Long.class);
            long remoteBefore=countFileObjects();
            String repeated=enqueue(init,runs,project);
            finish(processor,project,repeated);
            assertThat(count("data_file_revisions",project)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_object_versions WHERE file_id=?",Long.class,file)).isEqualTo(1);
            verifyBytes(file,"first version");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_storage_objects WHERE object_key NOT LIKE 'nas-directory-manifests/%'",Long.class)).isEqualTo(originalObjects);
            assertThat(countFileObjects()).isEqualTo(remoteBefore);
            Files.writeString(projectPath.resolve("current.txt"),"second version with changed size");Files.writeString(projectPath.resolve("新增.osgb"),"ordinary new file bytes");
            finish(processor,project,enqueue(init,runs,project));
            assertThat(count("data_file_revisions",project)).isEqualTo(3);verifyBytes(file,"second version with changed size");
            Files.move(projectPath.resolve("current.txt"),projectPath.resolve("重命名.txt"));
            finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT id FROM data_file_resources WHERE project_id=? AND original_name='重命名.txt' AND deleted=0",Long.class,project)).isEqualTo(file);
            assertThat(count("data_file_revisions",project)).isEqualTo(3);
            String recovery=enqueue(init,runs,project);Path offline=authority.resolve("offline");Files.move(projectPath,offline);
            assertThat(processor.runOne("source-offline")).isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM data_nas_initialization_runs WHERE run_handle=?",String.class,recovery)).isEqualTo("QUEUED");
            assertThat(jdbc.queryForObject("SELECT next_poll_at>CURRENT_TIMESTAMP(6) FROM data_nas_initialization_runs WHERE run_handle=?",Boolean.class,recovery)).isTrue();
            assertThat(jdbc.queryForObject("SELECT SUM(missing_count) FROM data_file_source_bindings WHERE project_id=?",Long.class,project)).isZero();
            Files.move(offline,projectPath);jdbc.update("UPDATE data_nas_initialization_runs SET next_poll_at=NULL WHERE run_handle=?",recovery);
            finish(processor,project,recovery);
            Files.delete(projectPath.resolve("重命名.txt"));
            finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT deleted FROM data_file_resources WHERE id=?",Integer.class,file)).isZero();
            finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT deleted FROM data_file_resources WHERE id=?",Integer.class,file)).isZero();
            jdbc.update("UPDATE data_file_resources SET source_state_updated_at=TIMESTAMPADD(HOUR,-25,CURRENT_TIMESTAMP) WHERE id=?",file);
            finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT deleted FROM data_file_resources WHERE id=?",Integer.class,file)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_revisions WHERE file_id=?",Long.class,file)).isEqualTo(2);
            verifyBytes(file,"second version with changed size"); // historical bytes preserved; no object delete
            long oldEmpty=jdbc.queryForObject("SELECT id FROM data_nas_directory_records WHERE project_id=? AND relative_path='empty' AND deleted=0",Long.class,project);
            Files.move(projectPath.resolve("empty"),projectPath.resolve("renamed-empty"));
            finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT deleted FROM data_nas_directory_records WHERE id=?",Integer.class,oldEmpty)).isZero();
            Files.createDirectory(projectPath.resolve("empty"));finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT id FROM data_nas_directory_records WHERE project_id=? AND relative_path='empty' AND deleted=0",Long.class,project)).isEqualTo(oldEmpty);
            Files.delete(projectPath.resolve("empty"));finish(processor,project,enqueue(init,runs,project));
            String directoryRetirement=enqueue(init,runs,project);
            jdbc.update("UPDATE data_nas_initialization_runs SET updated_at=TIMESTAMPADD(HOUR,-25,CURRENT_TIMESTAMP) WHERE project_id=? AND status='COMPLETED'",project);
            finish(processor,project,directoryRetirement);
            assertThat(jdbc.queryForObject("SELECT deleted FROM data_nas_directory_records WHERE id=?",Integer.class,oldEmpty)).isEqualTo(1);
            Files.createDirectory(projectPath.resolve("empty"));finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT id FROM data_nas_directory_records WHERE project_id=? AND relative_path='empty' AND deleted=0",Long.class,project)).isNotEqualTo(oldEmpty);
            Files.createLink(projectPath.resolve("duplicate.osgb"),projectPath.resolve("新增.osgb"));
            finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_source_governance_items WHERE project_id=? AND evidence_kind='AMBIGUOUS_INVENTORY_IDENTITY'",Long.class,project)).isPositive();
            assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT id) FROM data_file_resources WHERE project_id=? AND original_name IN ('新增.osgb','duplicate.osgb') AND deleted=0",Long.class,project)).isEqualTo(2);
            jdbc.update("UPDATE data_nas_initialization_runs SET updated_at=TIMESTAMPADD(MINUTE,-10,CURRENT_TIMESTAMP) WHERE project_id=? AND status='COMPLETED'",project);
            jdbc.update("UPDATE data_asset_project_path_mappings SET enabled=0 WHERE id=?",mapping);assertThat(runs.dueCompleted(60,2)).isEmpty();
            jdbc.update("UPDATE data_asset_project_path_mappings SET enabled=1 WHERE id=?",mapping);
            jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=1");assertThat(runs.dueCompleted(60,2)).isEmpty();
            jdbc.update("UPDATE core_users SET status='ACTIVE' WHERE id=1");
            jdbc.update("UPDATE core_user_system_roles SET deleted=1 WHERE user_id=1");assertThat(runs.dueCompleted(60,2)).isEmpty();
            jdbc.update("UPDATE core_user_system_roles SET deleted=0 WHERE user_id=1");
            jdbc.update("UPDATE core_projects SET asset_status='ARCHIVED' WHERE id=?",project);assertThat(runs.dueCompleted(60,2)).isEmpty();
            jdbc.update("UPDATE core_projects SET asset_status='ACTIVE' WHERE id=?",project);
            Path protectedDirectory=Files.createDirectory(projectPath.resolve("protected"));Files.writeString(protectedDirectory.resolve("kept.txt"),"subtree coverage proof");
            finish(processor,project,enqueue(init,runs,project));
            long protectedFile=jdbc.queryForObject("SELECT id FROM data_file_resources WHERE project_id=? AND original_name='kept.txt'",Long.class,project);
            Path excludedTarget=temporary.resolve("excluded-target");Files.move(protectedDirectory,excludedTarget);Files.createSymbolicLink(protectedDirectory,excludedTarget);
            finish(processor,project,enqueue(init,runs,project));
            assertThat(jdbc.queryForObject("SELECT missing_count FROM data_file_source_bindings WHERE file_id=?",Integer.class,protectedFile)).isZero();
            Files.delete(protectedDirectory);Files.move(excludedTarget,protectedDirectory);finish(processor,project,enqueue(init,runs,project));
            // macOS same-inode case-only Files.move can be a no-op: force an actual directory-entry rename.
            Files.move(projectPath.resolve("renamed-empty"),projectPath.resolve("case-intermediate"));
            Files.move(projectPath.resolve("case-intermediate"),projectPath.resolve("Renamed-Empty"));
            try(var names=Files.list(projectPath)) {assertThat(names.map(p->p.getFileName().toString()).toList()).contains("Renamed-Empty");}
            finish(processor,project,enqueue(init,runs,project));
            assertThat(directories.findActiveIntakePath(project,"Renamed-Empty")).isPresent();
            assertThat(directories.findActiveIntakePath(project,"Renamed-Empty").orElseThrow().relativePath()).isEqualTo("Renamed-Empty");
            String pause=enqueue(init,runs,project);var paused=init.pause(1,root.projectHandle(),pause,0);
            assertThat(runs.dueCompleted(60,2)).isEmpty();
            init.cancel(1,root.projectHandle(),pause,paused.rowVersion());assertThat(runs.dueCompleted(60,2)).isEmpty();
            var registered=runs.root(root.projectHandle(),false);
            var incomplete=init.start(1,root.projectHandle(),registered.rowVersion(),"incomplete-proof","RECONCILE");
            var incompleteLease=init.claim(1,root.projectHandle(),incomplete.runHandle(),0,"incomplete-proof",120);
            jdbc.update("INSERT INTO data_nas_intake_inventory(run_handle,checkpoint_payload,checkpoint_digest,inventory_pass) VALUES (?,X'00',?,'ENUMERATE')",incomplete.runHandle(),"a".repeat(64));
            long observations=jdbc.queryForObject("SELECT SUM(missing_count) FROM data_file_source_bindings WHERE project_id=?",Long.class,project);
            assertThatThrownBy(()->init.withLease(incompleteLease,(r,current)->reconcile.observeMissing(project,1,mappings.requireById(mapping),incomplete.runHandle(),1,0)))
                .hasFieldOrPropertyWithValue("code","NAS_INTAKE_INVENTORY_NOT_COMPLETE");
            assertThat(jdbc.queryForObject("SELECT SUM(missing_count) FROM data_file_source_bindings WHERE project_id=?",Long.class,project)).isEqualTo(observations);
            init.withLease(incompleteLease,(r,current)->{runs.fail(incompleteLease);return null;});
            assertThat(runs.dueCompleted(60,2)).isEmpty();
            Files.writeString(evidence.resolve("worker-integration-success.json"),mapper.writeValueAsString(Map.of("project",project,"file",file,
                "schema",schema,"bucket",bucket,"checks",List.of("initialization","unchanged-no-copy-or-revision","new-file","changed-content","identity-move","offline-recovery","two-observations-plus-24h","historical-content-retained","pause-cancel-not-resumed","directory-rename-retire-reappearance","ambiguous-hardlink-not-merged","disabled-mapping-user-revoked-role-archived-project","incomplete-inventory-never-retires","failed-not-retried","excluded-subtree-not-misclassified-missing","case-only-directory-rename"))));
        }
    }
    static String enqueue(NasInitializationApplicationService init,NasInitializationRepository runs,long project) {
        jdbc.update("UPDATE data_nas_initialization_runs SET updated_at=TIMESTAMPADD(MINUTE,-10,CURRENT_TIMESTAMP) WHERE project_id=? AND status='COMPLETED'",project);
        var candidate=runs.dueCompleted(60,2).stream().filter(c->runs.root(c.projectHandle(),false).projectId()==project).findFirst().orElseThrow();
        String run=init.synchronizeCompleted(candidate).runHandle();
        assertThatThrownBy(()->init.synchronizeCompleted(candidate)).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        assertThat(runs.dueCompleted(60,2)).isEmpty();return run;
    }
    static void finish(NasProjectIntakeProcessor processor,long project,String run) {
        for(int i=0;i<150;i++) {
            var state=jdbc.queryForMap("SELECT status,phase,next_poll_at FROM data_nas_initialization_runs WHERE run_handle=?",run);
            if("COMPLETED".equals(state.get("status")))return;
            assertThat(state.get("status")).withFailMessage("Worker run failed: %s",state).isIn("QUEUED","RUNNING");
            if(!processor.runOne("isolated-sync-"+i)) {
                var details=jdbc.queryForList("SELECT publication_state,failure_code,retry_after FROM data_nas_intake_entries WHERE run_handle=?",run);
                fail("No claimable work: "+state+" entries="+details);
            }
        }fail("Worker did not complete within bounded steps");
    }
    static long count(String table,long project){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE project_id=?",Long.class,project);}
    static long countFileObjects() throws Exception {
        long count=0;for(var item:minio.listObjects(ListObjectsArgs.builder().bucket(bucket).recursive(true).build()))
            if(!item.get().objectName().startsWith("nas-directory-manifests/"))count++;
        return count;
    }
    static String sha(Path path) throws Exception {return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));}
    static void verifyBytes(long file,String expected) throws Exception {
        var row=jdbc.queryForMap("SELECT object.bucket,object.object_key FROM data_file_resources file JOIN data_file_revisions rev ON rev.id=file.current_revision_id JOIN data_file_revision_objects binding ON binding.revision_id=rev.id AND binding.current_read=1 JOIN data_file_object_versions version ON version.id=binding.object_version_id JOIN data_storage_objects object ON object.id=version.storage_object_id WHERE file.id=?",file);
        try(var input=minio.getObject(GetObjectArgs.builder().bucket(row.get("bucket").toString()).object(row.get("object_key").toString()).build())) {
            assertThat(new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(expected);
        }
    }
}
