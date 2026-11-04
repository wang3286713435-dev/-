package com.zhuoyu.delivery.datasteward.officepreview;

import com.zhuoyu.delivery.datasteward.filetask.*;
import com.zhuoyu.delivery.datasteward.revision.*;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class OfficePreviewIntentTest {
    private NamedParameterJdbcTemplate jdbc;
    private FileTaskStore tasks;
    private StorageService storage;
    private OfficePreviewService service;
    private DataSourceTransactionManager manager;
    private RevisionContentAccessService sources;
    private FileRevisionRepository.RevisionRecord revision;
    private final String sha="a".repeat(64);
    @BeforeEach void setup() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        jdbc=new NamedParameterJdbcTemplate(ds); manager=new DataSourceTransactionManager(ds);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE data_preview_artifacts(id BIGINT AUTO_INCREMENT PRIMARY KEY,file_id BIGINT,artifact_type VARCHAR(64),
            provider VARCHAR(32),content_type VARCHAR(255),preview_status VARCHAR(32),storage_state VARCHAR(32),
            office_key CHAR(64) UNIQUE,office_project_id BIGINT,office_source_revision_id BIGINT,office_source_checksum CHAR(64),
            office_engine_profile VARCHAR(100),office_bucket VARCHAR(255),office_object_key VARCHAR(1024),
            created_by BIGINT,updated_by BIGINT,office_task_uuid CHAR(36),office_object_version VARCHAR(255),checksum VARCHAR(128),
            size_bytes BIGINT,deleted INT DEFAULT 0,office_lease_epoch BIGINT DEFAULT 0,office_error_code VARCHAR(64),last_verified_at TIMESTAMP)
            """);
        jdbc.getJdbcTemplate().execute("CREATE TABLE data_collaboration_file_tasks(id BIGINT,task_uuid VARCHAR(36),lease_epoch BIGINT,lease_token VARCHAR(100),state VARCHAR(24),lease_expires_at TIMESTAMP)");
        jdbc.getJdbcTemplate().execute("CREATE TABLE data_office_preview_object_intents(artifact_id BIGINT,lease_epoch BIGINT,bucket VARCHAR(255),object_key VARCHAR(1024),object_version VARCHAR(255),checksum VARCHAR(64),size_bytes BIGINT,state VARCHAR(24) DEFAULT 'PLANNED',UNIQUE(artifact_id,lease_epoch))");
        var revisions=mock(FileRevisionRepository.class);
        revision=mock(FileRevisionRepository.RevisionRecord.class);
        when(revision.originalName()).thenReturn("项目报告.docx"); when(revision.checksum()).thenReturn(sha);
        when(revision.status()).thenReturn("READY"); when(revision.sizeBytes()).thenReturn(120L);
        when(revisions.findById(1L,2L,3L)).thenReturn(Optional.of(revision));
        tasks=mock(FileTaskStore.class); var task=mock(FileTaskStore.TaskSnapshot.class);
        when(task.taskUuid()).thenReturn(UUID.fromString("01234567-0000-0000-0000-000000000001"));
        when(tasks.createOrFind(any())).thenReturn(task);
        storage=mock(StorageService.class); when(storage.officePreviewBucket()).thenReturn("fixture-only");
        sources=mock(RevisionContentAccessService.class);
        service=new OfficePreviewService(jdbc,revisions,sources,storage,tasks,manager,
            "/fixture/LibreOffice.app/Contents/MacOS/soffice","/fixture/jobs","lo-test/pdf-v1");
    }
    @Test void processingResponseKeepsOneDurableIntentAfterOuterRollbackAndReusesIt() {
        for(int i=0;i<2;i++) {
            assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> service.prepare(1,2,3,sha,7)))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OFFICE_PREVIEW_PROCESSING");
        }
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT COUNT(*) FROM data_preview_artifacts",Integer.class)).isEqualTo(1);
        verify(tasks,times(1)).createOrFind(argThat(task -> task.taskType()==FileTaskStore.TaskType.OFFICE_PREVIEW
            && task.items().getFirst().sourceRevisionId()==3L && task.items().getFirst().sourceChecksum().equals(sha)));
        verify(storage,never()).writeOfficePreview(anyString(),anyString(),any(),anyString());
    }
    @Test void nonOfficeRetryIsRejectedBeforeAnyQueueMutation() {
        when(revision.originalName()).thenReturn("unsupported.pdf");
        assertThatThrownBy(()->service.retry(1,2,3,sha,7)).isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("OFFICE_PREVIEW_UNSUPPORTED");
        verifyNoInteractions(tasks);
    }
    @Test void wrongSourceChecksumNeverCreatesIntentOrWritesObject() {
        assertThatThrownBy(() -> service.prepare(1,2,3,"b".repeat(64),7)).isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("OFFICE_SOURCE_CHANGED");
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT COUNT(*) FROM data_preview_artifacts",Integer.class)).isZero();
        verifyNoInteractions(tasks);
    }
    @Test void aTicketForAnotherArtifactCannotOpenPdf() {
        assertThatThrownBy(() -> service.prepare(1,2,3,sha,7)).isInstanceOf(BusinessException.class);
        jdbc.getJdbcTemplate().update("UPDATE data_preview_artifacts SET preview_status='AVAILABLE',office_object_version='v1',checksum=?,size_bytes=10",sha);
        assertThatThrownBy(() -> service.open(999,1,2,3,sha)).isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("OFFICE_ARTIFACT_UNAVAILABLE");
        verify(storage,never()).openOfficePreview(anyString(),anyString(),anyString(),anyString(),anyLong());
    }
    @Test void physicalWriteAlwaysHasCommittedIntentAndPublishesOnlyWithLiveLease() throws Exception {
        var control=workerFixture();
        when(storage.writeOfficePreview(anyString(),anyString(),any(),anyString())).thenAnswer(invocation -> {
            assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT state FROM data_office_preview_object_intents",String.class)).isEqualTo("PLANNED");
            return new StorageService.ObjectWriteResult("MINIO","fixture-only",invocation.getArgument(1),"etag",sha,"application/pdf",12L,sha,java.time.Instant.now(),"exact-v1");
        });
        assertThat(service.convert(control,item()).succeeded()).isTrue();
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT preview_status FROM data_preview_artifacts",String.class)).isEqualTo("AVAILABLE");
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT office_object_version FROM data_preview_artifacts",String.class)).isEqualTo("exact-v1");
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT state FROM data_office_preview_object_intents",String.class)).isEqualTo("PUBLISHED");
    }
    @Test void leaseLostAfterUploadKeepsVerifiedIntentButCannotPublishArtifact() throws Exception {
        var control=workerFixture();
        when(storage.writeOfficePreview(anyString(),anyString(),any(),anyString())).thenAnswer(invocation -> {
            jdbc.getJdbcTemplate().update("UPDATE data_collaboration_file_tasks SET lease_epoch=2,lease_token='new-owner'");
            return new StorageService.ObjectWriteResult("MINIO","fixture-only",invocation.getArgument(1),"etag",sha,"application/pdf",12L,sha,java.time.Instant.now(),"exact-v1");
        });
        assertThat(service.convert(control,item()).succeeded()).isFalse();
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT preview_status FROM data_preview_artifacts",String.class)).isNotEqualTo("AVAILABLE");
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT state FROM data_office_preview_object_intents",String.class)).isEqualTo("VERIFIED");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"OFFICE_BUCKET_VERSIONING_REQUIRED","OFFICE_BUCKET_VERSIONING_UNAVAILABLE"})
    void approvedStorageDiagnosticsPersistWithoutRawDetails(String code) throws Exception {
        var control=workerFixture();
        when(storage.writeOfficePreview(anyString(),anyString(),any(),anyString())).thenThrow(
            new BusinessException(code,"sensitive endpoint credential details",org.springframework.http.HttpStatus.PRECONDITION_FAILED));
        var outcome=service.convert(control,item());
        assertThat(outcome.errorCode()).isEqualTo(code);
        assertThat(outcome.errorMessage()).doesNotContain("sensitive","credential","endpoint");
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT office_error_code FROM data_preview_artifacts",String.class)).isEqualTo(code);
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT preview_status FROM data_preview_artifacts",String.class)).isEqualTo("FAILED");
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT state FROM data_office_preview_object_intents",String.class)).isEqualTo("PLANNED");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @org.junit.jupiter.params.provider.ValueSource(strings={"INTERNAL_sensitive_detail"})
    void unapprovedBusinessCodeRemainsGeneric(String code) throws Exception {
        var control=workerFixture();
        when(storage.writeOfficePreview(anyString(),anyString(),any(),anyString())).thenThrow(
            new BusinessException(code,"sensitive endpoint",org.springframework.http.HttpStatus.CONFLICT));
        var outcome=service.convert(control,item());
        assertThat(outcome.errorCode()).isEqualTo("OFFICE_PREVIEW_FAILED");
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT office_error_code FROM data_preview_artifacts",String.class)).isEqualTo("OFFICE_PREVIEW_FAILED");
    }
    private FileTaskExecutionControl workerFixture() throws Exception {
        assertThatThrownBy(() -> service.prepare(1,2,3,sha,7)).isInstanceOf(BusinessException.class);
        jdbc.getJdbcTemplate().update("INSERT INTO data_collaboration_file_tasks VALUES(1,'01234567-0000-0000-0000-000000000001',1,'lease-token','RUNNING',TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))");
        var control=mock(FileTaskExecutionControl.class);
        when(control.fence()).thenReturn(new FileTaskExecutionControl.Fence(1,UUID.fromString("01234567-0000-0000-0000-000000000001"),FileTaskStore.TaskType.OFFICE_PREVIEW,"test",1,"lease-token"));
        var content=new StorageService.StoredResource(new org.springframework.core.io.ByteArrayResource(new byte[120]),"application/octet-stream",120L,"MINIO","OBJECT_STORED","test",false,null,"HEALTHY",true,null);
        when(sources.openRevision(1L,2L,3L,sha)).thenReturn(new RevisionContentAccessService.FixedContent(1L,2L,3L,9L,sha,content));
        var converter=mock(BoundedOfficeConverter.class);
        when(converter.convert(any(),any(),any())).thenReturn(new BoundedOfficeConverter.Pdf("%PDF-fixture".getBytes(),sha,1));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"converter",converter);
        return control;
    }
    private FileTaskStore.TaskItemSnapshot item() {
        var item=mock(FileTaskStore.TaskItemSnapshot.class);
        when(item.projectId()).thenReturn(1L); when(item.sourceFileId()).thenReturn(2L);
        when(item.sourceRevisionId()).thenReturn(3L); when(item.sourceChecksum()).thenReturn(sha);when(item.ordinal()).thenReturn(1);
        return item;
    }

}
