package com.zhuoyu.delivery.datasteward.revision;

import static org.assertj.core.api.Assertions.*;

import java.util.UUID;
import java.time.Instant;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ContentSafety;
import com.zhuoyu.delivery.shared.exception.BusinessException;

@EnabledIfEnvironmentVariable(named = "CONTENT_EVIDENCE_MYSQL_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FileContentEvidenceMysqlIntegrationTest {
    static JdbcTemplate admin, jdbc;
    static DriverManagerDataSource source;
    static String schema;

    @BeforeAll static void database() {
        String url = System.getenv("CONTENT_EVIDENCE_MYSQL_URL");
        if (!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{4,5}/mysql(?:\\?.*)?")
            || url.startsWith("jdbc:mysql://127.0.0.1:3306/")) throw new IllegalArgumentException("Disposable loopback MySQL required");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        schema = "content_evidence_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source = new DriverManagerDataSource(url.replace("/mysql", "/" + schema), "root", "");
        jdbc = new JdbcTemplate(source);
        migration("113").migrate();
    }

    @AfterAll static void cleanup() {
        if (admin != null && schema != null) admin.execute("DROP DATABASE `" + schema + "`");
    }

    @Test @Order(1) void v114AddsAnEmptyVersionedEvidenceLedgerWithoutRewritingHistory() {
        var before = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(migration("114").migrate().migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=113 ORDER BY installed_rank")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_content_evidence", Integer.class)).isZero();
    }

    @Test @Order(2) void cleanupGuardsPreserveTheRealEvidenceMigrationAndOrdinaryPublication() {
        var before = jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
        assertThat(migration("115").migrate().migrationsExecuted).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history "
            + "WHERE CAST(version AS UNSIGNED)<=114 ORDER BY installed_rank")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=0", Long.class)).isZero();
    }

    private static Flyway migration(String target) {
        return Flyway.configure().dataSource(source).locations(
            System.getProperty("nas.copy.test.migration-location", "classpath:db/migration")).target(target).load();
    }

    @Test void publishedNotScannedEvidenceIsExactAndIdempotent() {
        long id = fixture();
        var repository = new FileContentEvidenceRepository(new NamedParameterJdbcTemplate(source));
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var observed = Instant.parse("2026-11-02T00:00:00.123456Z");
        for (int repeat = 0; repeat < 2; repeat++) tx.executeWithoutResult(ignored ->
            repository.recordPublished(id, id, "a".repeat(64), 64, id, 2, "NOT_SCANNED", observed, null));
        var summary = repository.findCurrent(id, List.of(id)).get(id);
        assertThat(summary.integrityState().name()).isEqualTo("VERIFIED");
        assertThat(summary.scanState().name()).isEqualTo("NOT_SCANNED");
        assertThat(summary.scannedAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_content_evidence WHERE file_id=?", Integer.class, id)).isEqualTo(1);
    }

    @Test void freshProofOfIdenticalBytesPreservesOriginalSafeEvidenceWithoutDowngrade() {
        long id=fixture();
        var repository=repository();
        Instant observed=Instant.parse("2026-11-02T00:00:00.123456Z"), scanned=observed.plusSeconds(1);
        transaction().executeWithoutResult(ignored -> repository.recordPublished(id,id,"a".repeat(64),64,id,2,"SAFE",observed,scanned));
        var original=jdbc.queryForMap("SELECT * FROM data_file_content_evidence WHERE file_id=?",id);
        jdbc.update("UPDATE data_file_source_bindings SET row_version=5 WHERE id=?",id);
        transaction().executeWithoutResult(ignored -> repository.recordPublished(id,id,"a".repeat(64),64,id,4,"NOT_SCANNED",observed.plusSeconds(20),null));
        assertThat(jdbc.queryForMap("SELECT * FROM data_file_content_evidence WHERE file_id=?",id)).isEqualTo(original);
        assertThat(repository.findCurrent(id,List.of(id)).get(id).scannedAt()).isEqualTo(scanned.toString());
    }

    @Test void requiresWritableOwnerTransactionAndExactPostCasSource() {
        long id=fixture(), other=fixture();
        var repository=repository();
        assertThatThrownBy(() -> publish(repository,id,id,2)).isInstanceOfSatisfying(BusinessException.class,
            ex -> assertThat(ex.getCode()).isEqualTo("FILE_CONTENT_EVIDENCE_TRANSACTION_REQUIRED"));
        var readOnly=transaction(); readOnly.setReadOnly(true);
        assertThatThrownBy(() -> readOnly.executeWithoutResult(ignored -> publish(repository,id,id,2)))
            .isInstanceOf(BusinessException.class);
        for(long[] mismatch:List.of(new long[]{id,1},new long[]{id,3},new long[]{other,2})) {
            assertThatThrownBy(() -> transaction().executeWithoutResult(ignored -> publish(repository,id,mismatch[0],mismatch[1])))
                .isInstanceOfSatisfying(BusinessException.class,ex -> assertThat(ex.getCode()).isEqualTo("FILE_CONTENT_EVIDENCE_SOURCE_CHANGED"));
        }
        assertThat(repository.findCurrent(id,List.of(id)).get(id)).isEqualTo(ContentSafety.unknown());
    }

    @Test void invalidOrRejectedProofNeverCreatesEvidence() {
        long id=fixture(); var repository=repository();
        for(String state:List.of("REJECTED","UNKNOWN","SAFE")) {
            assertThatThrownBy(() -> transaction().executeWithoutResult(ignored -> repository.recordPublished(
                id,id,"a".repeat(64),64,id,2,state,Instant.now(),null))).isInstanceOf(BusinessException.class);
        }
        jdbc.update("UPDATE data_file_source_bindings SET checksum=? WHERE id=?","b".repeat(64),id);
        assertThatThrownBy(() -> transaction().executeWithoutResult(ignored -> publish(repository,id,id,2)))
            .isInstanceOf(BusinessException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_content_evidence WHERE file_id=?",Integer.class,id)).isZero();
    }

    @Test void mismatchedExistingEvidenceCannotBeOverwritten() {
        long id=fixture(); var repository=repository();
        transaction().executeWithoutResult(ignored -> publish(repository,id,id,2));
        jdbc.update("UPDATE data_file_content_evidence SET checksum=? WHERE file_id=?","b".repeat(64),id);
        assertThatThrownBy(() -> transaction().executeWithoutResult(ignored -> publish(repository,id,id,2)))
            .isInstanceOfSatisfying(BusinessException.class,ex -> assertThat(ex.getCode()).isEqualTo("FILE_CONTENT_EVIDENCE_CONFLICT"));
        assertThat(repository.findCurrent(id,List.of(id)).get(id)).isEqualTo(ContentSafety.unknown());
    }

    @Test void rollbackLeavesNoEvidenceAndOtherProjectRemainsUnknown() {
        long id=fixture(), other=fixture(); var repository=repository();
        transaction().executeWithoutResult(status -> {publish(repository,id,id,2); status.setRollbackOnly();});
        assertThat(repository.findCurrent(id,List.of(id)).get(id)).isEqualTo(ContentSafety.unknown());
        transaction().executeWithoutResult(ignored -> publish(repository,id,id,2));
        assertThat(repository.findCurrent(other,List.of(id,other)).values()).containsOnly(ContentSafety.unknown());
        assertThat(repository.findPublished(other,id,id,id,id,"a".repeat(64),64)).isEqualTo(ContentSafety.unknown());
    }

    @Test void currentRevisionAndObjectDriftNeverReuseOldEvidence() {
        var repository=repository();
        for(String mutation:List.of(
            "UPDATE data_file_resources SET current_revision_id=NULL WHERE id=?",
            "UPDATE data_file_revision_objects SET current_read=0 WHERE id=?",
            "UPDATE data_file_object_versions SET checksum=REPEAT('b',64) WHERE id=?",
            "UPDATE data_storage_objects SET size_bytes=65 WHERE id=?")) {
            long id=fixture(); transaction().executeWithoutResult(ignored -> publish(repository,id,id,2));
            jdbc.update(mutation,id);
            assertThat(repository.findCurrent(id,List.of(id)).get(id)).as(mutation).isEqualTo(ContentSafety.unknown());
            // A frozen share lookup still sees the original exact evidence; it cannot hide it behind current drift.
            assertThat(repository.findPublished(id,id,id,id,id,"a".repeat(64),64).blocksSharing()).isTrue();
            assertThat(repository.findPublished(id,id,id,id,id+1,"a".repeat(64),64)).isEqualTo(ContentSafety.unknown());
        }
    }

    @Test void aNewReadyRevisionOfTheSameBytesStillRequiresItsOwnExactBindingEvidence() {
        long id=fixture(); var repository=repository();
        transaction().executeWithoutResult(ignored -> publish(repository,id,id,2));
        jdbc.update("""
            INSERT INTO data_file_revisions(id,project_id,file_id,revision_no,version_label,source_upload_session_id,
                original_name,mime_type,size_bytes,checksum,status,uploaded_by)
            VALUES (?,?,?,2,'V2',?,'evidence.ifc','application/octet-stream',64,?,'READY',1)
            """,id+1,id,id,"evidence-v2-"+id,"a".repeat(64));
        jdbc.update("UPDATE data_file_revision_objects SET current_read=0 WHERE id=?",id);
        jdbc.update("UPDATE data_file_object_versions SET active=0 WHERE id=?",id);
        jdbc.update("INSERT INTO data_file_object_versions(id,file_id,storage_object_id,active,checksum,size_bytes,last_verified_at) VALUES (?,?,?,1,?,64,CURRENT_TIMESTAMP)",id+1,id,id,"a".repeat(64));
        jdbc.update("INSERT INTO data_file_revision_objects(id,project_id,file_id,revision_id,object_version_id,binding_type,current_read) VALUES (?,?,?,?,?,'OBJECTIFICATION_PROVEN',1)",id+1,id,id,id+1,id+1);
        jdbc.update("UPDATE data_file_resources SET current_revision_id=? WHERE id=?",id+1,id);
        assertThat(repository.findCurrent(id,List.of(id)).get(id)).isEqualTo(ContentSafety.unknown());
        assertThat(repository.findPublished(id,id,id+1,id+1,id+1,"a".repeat(64),64)).isEqualTo(ContentSafety.unknown());
        assertThat(repository.findPublished(id,id,id,id,id,"a".repeat(64),64).blocksSharing()).isTrue();
    }

    @Test void batchLookupUsesOneQueryAndDoesNotLeakEvidenceAcrossProjects() {
        long id=fixture(), other=fixture();
        var named=org.mockito.Mockito.spy(new NamedParameterJdbcTemplate(source));
        var repository=new FileContentEvidenceRepository(named);
        transaction().executeWithoutResult(ignored -> publish(repository,id,id,2));
        org.mockito.Mockito.clearInvocations(named);
        var result=repository.findCurrent(id,List.of(id,other,id+1));
        assertThat(result.get(id).scanState().name()).isEqualTo("NOT_SCANNED");
        assertThat(result.get(other)).isEqualTo(ContentSafety.unknown());
        assertThat(result.get(id+1)).isEqualTo(ContentSafety.unknown());
        org.mockito.Mockito.verify(named,org.mockito.Mockito.times(1)).query(org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(java.util.Map.class),org.mockito.ArgumentMatchers.any(org.springframework.jdbc.core.RowMapper.class));
    }

    @Test void tenConcurrentReproofsCreateOneImmutableEvidenceRow() throws Exception {
        long id=fixture(); var repository=repository();
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(10)) {
            var start=new java.util.concurrent.CountDownLatch(1);
            var tasks=new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for(int i=0;i<10;i++) tasks.add(executor.submit(() -> {
                try {start.await();} catch(InterruptedException ex) {throw new RuntimeException(ex);}
                transaction().executeWithoutResult(ignored -> publish(repository,id,id,2));
            }));
            start.countDown();
            for(var task:tasks) task.get(15,java.util.concurrent.TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_file_content_evidence WHERE file_id=?",Integer.class,id)).isEqualTo(1);
    }

    private static FileContentEvidenceRepository repository() {return new FileContentEvidenceRepository(new NamedParameterJdbcTemplate(source));}
    private static TransactionTemplate transaction() {return new TransactionTemplate(new DataSourceTransactionManager(source));}
    private static void publish(FileContentEvidenceRepository repository,long id,long binding,long proofVersion) {
        repository.recordPublished(id,id,"a".repeat(64),64,binding,proofVersion,"NOT_SCANNED",Instant.now(),null);
    }

    static long nextId = 9_100_000;

    @Test void catalogListAndQuickDetailExposeCurrentEvidenceAndKeepInternalCapabilities() {
        long id=fixture(); var named=new NamedParameterJdbcTemplate(source);
        var evidence=repository(); transaction().executeWithoutResult(ignored -> publish(evidence,id,id,2));
        var authorization=org.mockito.Mockito.mock(com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService.class);
        org.mockito.Mockito.when(authorization.isAllowed(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        var catalog=new com.zhuoyu.delivery.datasteward.asset.application.CatalogApplicationService(
            new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named),
            org.mockito.Mockito.mock(com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository.class),named,
            org.mockito.Mockito.mock(com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor.class),
            org.mockito.Mockito.mock(com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService.class),
            org.mockito.Mockito.mock(com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService.class),authorization,
            new com.zhuoyu.delivery.datasteward.asset.application.FileCapabilityPolicy(),
            org.mockito.Mockito.mock(com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.class));
        var page=catalog.listCatalogFiles(1L,id,null,null,null,null,null,null,null,null,false,1,200);
        assertThat(page.items()).singleElement().satisfies(file -> {
            assertThat(file.contentSafety().scanState().name()).isEqualTo("NOT_SCANNED");
            assertThat(file.capabilities().allowedActions()).contains(com.zhuoyu.delivery.shared.contract.file.FileAction.PREVIEW,
                com.zhuoyu.delivery.shared.contract.file.FileAction.DOWNLOAD).doesNotContain(com.zhuoyu.delivery.shared.contract.file.FileAction.SHARE);
        });
        assertThat(catalog.getCatalogFileDetail(1L,id).contentSafety()).isEqualTo(page.items().getFirst().contentSafety());
        jdbc.update("UPDATE data_file_resources SET current_revision_id=NULL WHERE id=?",id);
        assertThat(catalog.getCatalogFileDetail(1L,id).contentSafety()).isEqualTo(ContentSafety.unknown());
    }

    @Test void unifiedFilesV2ListAndDetailExposeTheSameExactCurrentEvidence() {
        long id=fixture();
        jdbc.update("UPDATE data_file_resources SET original_name='evidence.pdf',file_kind='DOCUMENT',mime_type='application/pdf' WHERE id=?",id);
        jdbc.update("UPDATE data_file_revisions SET original_name='evidence.pdf',mime_type='application/pdf' WHERE id=?",id);
        var evidence=repository(); transaction().executeWithoutResult(ignored -> publish(evidence,id,id,2));
        jdbc.update("INSERT INTO data_nas_directory_records(id,project_id,relative_path,display_name,root_node) VALUES (?,?,'','Evidence root',1)",id,id);
        jdbc.update("INSERT INTO data_project_storage_workspaces(project_id,namespace_key,root_directory_id,storage_mode) VALUES (?,REPLACE(UUID(),'-',''),?,'OBJECT_PRIMARY')",id,id);
        jdbc.update("UPDATE data_file_resources SET logical_directory_id=?,logical_path='evidence.pdf' WHERE id=?",id,id);
        var codec=new com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec();
        var gateway=new com.zhuoyu.delivery.integration.collaboration.DataHubUnifiedFileQueryGatewayAdapter(new NamedParameterJdbcTemplate(source),codec);
        String uuid=jdbc.queryForObject("SELECT asset_uuid FROM data_file_resources WHERE id=?",String.class,id);
        String handle=codec.fileHandle(uuid,com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode.CANONICAL);
        var detail=gateway.detail(id,handle);
        assertThat(detail.access().contentSafety().scanState().name()).isEqualTo("NOT_SCANNED");
        assertThat(detail.access().allowedActions()).contains(com.zhuoyu.delivery.shared.contract.file.FileAction.PREVIEW,
            com.zhuoyu.delivery.shared.contract.file.FileAction.DOWNLOAD).doesNotContain(com.zhuoyu.delivery.shared.contract.file.FileAction.SHARE);
        assertThat(gateway.root(id,20,null).items()).singleElement().satisfies(file ->
            assertThat(file.access().contentSafety()).isEqualTo(detail.access().contentSafety()));
        jdbc.update("UPDATE data_project_storage_workspaces SET directory_projection_state='READY' WHERE project_id=?",id);
        assertThat(gateway.detail(id,handle).access().contentSafety()).isEqualTo(detail.access().contentSafety());
        assertThat(gateway.root(id,20,null).items()).singleElement().satisfies(file ->
            assertThat(file.access().contentSafety()).isEqualTo(detail.access().contentSafety()));
        jdbc.update("UPDATE data_file_resources SET current_revision_id=NULL WHERE id=?",id);
        assertThat(gateway.detail(id,handle).access().contentSafety()).isEqualTo(ContentSafety.unknown());
    }

    @Test void legacyFileListAndDetailProjectTheCurrentEvidenceWithoutPerFileQueries() {
        long id = fixture();
        var named = org.mockito.Mockito.spy(new NamedParameterJdbcTemplate(source));
        var evidence = new FileContentEvidenceRepository(named);
        new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(ignored ->
            evidence.recordPublished(id,id,"a".repeat(64),64,id,2,"NOT_SCANNED",Instant.now(),null));
        var files = new com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository(named);
        assertThat(files.getFileByIdPlain(id).orElseThrow().contentSafety().scanState().name()).isEqualTo("NOT_SCANNED");
        assertThat(files.listFileById(1L,id)).singleElement().satisfies(file ->
            assertThat(file.contentSafety().scanState().name()).isEqualTo("NOT_SCANNED"));
        org.mockito.Mockito.clearInvocations(named);
        var rows=files.listFiles(1L,id,null,null,null,null,null,null,null,null,0,200);
        assertThat(rows).singleElement().satisfies(file -> assertThat(file.contentSafety().scanState().name()).isEqualTo("NOT_SCANNED"));
        org.mockito.Mockito.verify(named,org.mockito.Mockito.times(1)).query(org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class),
            org.mockito.ArgumentMatchers.any(org.springframework.jdbc.core.RowMapper.class));
    }

    static long fixture() {
        long id = nextId += 10;
        jdbc.update("INSERT INTO core_projects(id,code,name,industry_type) VALUES (?,?,'Evidence fixture','TEST')", id, "EVID-" + id);
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (1,?,1)", id);
        jdbc.update("INSERT INTO data_asset_project_path_mappings(id,project_id,nas_path) VALUES (?,?,?)", id, id, "/isolated/evidence/" + id);
        jdbc.update("""
            INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,checksum,storage_uri,storage_provider)
            VALUES (?,?,UUID(),'evidence.ifc','MODEL',64,?,?,'NAS')
            """, id, id, "a".repeat(64), "nas:///isolated/evidence/" + id + "/evidence.ifc");
        jdbc.update("""
            INSERT INTO data_file_source_bindings(id,file_id,asset_uuid,project_id,mapping_id,source_locator,source_path_digest,
              size_bytes,source_mtime_millis,checksum,content_state,stable_observation_count,objectified_size_bytes,
              objectified_source_mtime_millis,objectified_checksum,row_version)
            SELECT id,id,asset_uuid,project_id,?,?,?,64,1000,?,'IN_SYNC',2,64,1000,?,3
            FROM data_file_resources WHERE id=?
            """, id, "/isolated/evidence/" + id + "/evidence.ifc", "b".repeat(64), "a".repeat(64), "a".repeat(64), id);
        jdbc.update("INSERT INTO data_storage_objects(id,provider,bucket,object_key,checksum,size_bytes,source_provider,last_verified_at) VALUES (?,'MINIO','isolated',?,?,64,'NAS',CURRENT_TIMESTAMP)",
            id, "evidence/" + id, "a".repeat(64));
        jdbc.update("INSERT INTO data_file_object_versions(id,file_id,storage_object_id,active,checksum,size_bytes,last_verified_at) VALUES (?,?,?,1,?,64,CURRENT_TIMESTAMP)", id, id, id, "a".repeat(64));
        jdbc.update("""
            INSERT INTO data_file_revisions(id,project_id,file_id,revision_no,version_label,source_upload_session_id,original_name,mime_type,size_bytes,checksum,status,uploaded_by)
            VALUES (?,?,?,1,'V1',?,'evidence.ifc','application/octet-stream',64,?,'READY',1)
            """, id, id, id, "evidence-" + id, "a".repeat(64));
        jdbc.update("UPDATE data_file_resources SET current_revision_id=? WHERE id=?", id, id);
        jdbc.update("INSERT INTO data_file_revision_objects(id,project_id,file_id,revision_id,object_version_id,binding_type,current_read) VALUES (?,?,?,?,?,'OBJECTIFICATION_PROVEN',1)", id, id, id, id, id);
        return id;
    }
}
