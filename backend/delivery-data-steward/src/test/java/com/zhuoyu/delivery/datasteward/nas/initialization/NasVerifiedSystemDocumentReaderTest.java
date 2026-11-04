package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import com.zhuoyu.delivery.datasteward.nas.metadata.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class NasVerifiedSystemDocumentReaderTest {
    final Path root=Path.of("/isolated/authority/project");
    final Instant updated=Instant.parse("2026-11-05T00:00:00Z");
    final ProjectMetadataDocument doc=new ProjectMetadataDocument(1,3,"NAS-3","Project",null,null,"CNY",null,null,null,null,1,updated);
    JdbcTemplate sql;
    NasProjectRootScanner scanner;
    ProjectMetadataFileStore store;
    NasVerifiedSystemDocumentReader reader;
    @BeforeEach void setup() throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");sql=new JdbcTemplate(ds);
        sql.execute("CREATE TABLE core_projects(id BIGINT,code VARCHAR,status VARCHAR,deleted INT)");
        sql.execute("CREATE TABLE data_asset_project_path_mappings(id BIGINT,project_id BIGINT,nas_path VARCHAR,provider_code VARCHAR,enabled BOOLEAN,deleted INT)");
        sql.execute("CREATE TABLE data_nas_initialization_roots(project_id BIGINT,mapping_id BIGINT,mapping_path_digest VARCHAR,root_identity_digest VARCHAR,row_version BIGINT)");
        sql.execute("CREATE TABLE data_nas_project_metadata_intents(project_id BIGINT,root_identity_digest VARCHAR,operation_id VARCHAR,document_sha256 VARCHAR,file_identity VARCHAR,size_bytes BIGINT,document_version BIGINT,document_updated_at TIMESTAMP,row_version BIGINT,state VARCHAR)");
        sql.update("INSERT INTO core_projects VALUES(3,'NAS-3','ACTIVE',0)");
        sql.update("INSERT INTO data_asset_project_path_mappings VALUES(8,3,?,'NAS',TRUE,0)",root.toString());
        sql.update("INSERT INTO data_nas_initialization_roots VALUES(3,8,?,'ROOT',1)",NasInitializationApplicationService.digest(root.toString()));
        sql.update("INSERT INTO data_nas_project_metadata_intents VALUES(3,'ROOT','operation','SHA','12:34',123,1,?,1,'VERIFIED')",java.sql.Timestamp.from(updated));
        scanner=mock(NasProjectRootScanner.class);store=mock(ProjectMetadataFileStore.class);
        var boundary=mock(ProjectMetadataBoundary.class);when(boundary.store()).thenReturn(store);
        when(scanner.admitWorkerRoot(root,"ROOT","operation")).thenReturn(new AdmittedRoot("operation",root.getParent(),root,"AUTH","ROOT","store","test"));
        when(store.read(any(),eq(3L),eq("operation"))).thenReturn(new ProjectMetadataFileStore.ReadResult(doc,"SHA",123,"12:34"));
        reader=new NasVerifiedSystemDocumentReader(new NamedParameterJdbcTemplate(ds),scanner,boundary);
    }
    @Test void exactCurrentVerifiedDocumentIsExcludedWithReadOnlyOperation() throws Exception {
        assertThat(reader.isVerified(3,8,root.resolve("项目属性.json"))).isTrue();
        verify(store).read(any(),eq(3L),eq("operation"));
        verify(store,never()).createOrVerify(any(),any(),any());
        assertThat(sql.queryForObject("SELECT row_version FROM data_nas_project_metadata_intents",Long.class)).isEqualTo(1);
    }
    @Test void filenameAloneNestedCopyOtherMappingAndOtherProjectAreNeverHidden() {
        assertThat(reader.isVerified(3,8,root.resolve("business.txt"))).isFalse();
        assertThat(reader.isVerified(3,8,root.resolve("nested/项目属性.json"))).isFalse();
        assertThat(reader.isVerified(4,8,root.resolve("项目属性.json"))).isFalse();
        assertThat(reader.isVerified(3,9,root.resolve("项目属性.json"))).isFalse();
        verifyNoInteractions(scanner,store);
    }
    @ParameterizedTest @ValueSource(strings={
        "UPDATE data_nas_project_metadata_intents SET state='FAILED'",
        "UPDATE data_nas_project_metadata_intents SET root_identity_digest='OTHER'",
        "UPDATE data_nas_initialization_roots SET mapping_path_digest='CHANGED'",
        "UPDATE data_asset_project_path_mappings SET enabled=FALSE",
        "UPDATE core_projects SET deleted=1"})
    void invalidSqlProofRemainsVisible(String mutation) { sql.execute(mutation);assertThat(reader.isVerified(3,8,root.resolve("项目属性.json"))).isFalse();verifyNoInteractions(scanner,store); }
    @ParameterizedTest @ValueSource(strings={"digest","identity","version","code"})
    void externalContentOrIdentityChangesRemainVisible(String change) throws Exception {
        var actual=new ProjectMetadataFileStore.ReadResult(
            new ProjectMetadataDocument(1,3,change.equals("code")?"OTHER":"NAS-3","Project",null,null,"CNY",null,null,null,null,change.equals("version")?2:1,updated),
            change.equals("digest")?"OTHER":"SHA",123,change.equals("identity")?"56:78":"12:34");
        when(store.read(any(),eq(3L),eq("operation"))).thenReturn(actual);
        assertThat(reader.isVerified(3,8,root.resolve("项目属性.json"))).isFalse();
    }
    @Test void concurrentSqlChangeDuringReadRemainsVisible() throws Exception {
        when(store.read(any(),eq(3L),eq("operation"))).thenAnswer(call->{sql.execute("UPDATE data_nas_initialization_roots SET row_version=2");return new ProjectMetadataFileStore.ReadResult(doc,"SHA",123,"12:34");});
        assertThat(reader.isVerified(3,8,root.resolve("项目属性.json"))).isFalse();
    }
    @Test void missingSourceCannotRecreateOrHide() throws Exception {
        when(store.read(any(),eq(3L),eq("operation"))).thenThrow(new MetadataFailure(MetadataFailure.Reason.METADATA_NOT_FOUND));
        assertThat(reader.isVerified(3,8,root.resolve("项目属性.json"))).isFalse();
        verify(store,never()).createOrVerify(any(),any(),any());
    }
}
