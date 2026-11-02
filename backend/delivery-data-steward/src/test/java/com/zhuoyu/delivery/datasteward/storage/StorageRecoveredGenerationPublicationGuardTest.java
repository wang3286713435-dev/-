package com.zhuoyu.delivery.datasteward.storage;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileStorageStatusResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.StorageObjectificationIntegrityIssue;
import com.zhuoyu.delivery.datasteward.revision.ObjectifiedFileRevisionProjector;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class StorageRecoveredGenerationPublicationGuardTest {
    @Test void aMirrorDifferentFromScannedContentNeverReachesThePublicationTransaction() {
        run(false);
    }
    @Test void scannerFailureNeverUploadsOrPublishesANewObject() {
        run(true);
    }

    @Test void ordinaryGenerationWithoutFailureHistoryStillRequiresScan() {
        run(true, false);
    }

    @Test void sizeOnlyObjectAdoptionCannotBypassTheRepairScanner() throws Exception {
        var fixture=integrityFixture();
        when(fixture.safety.prepareForRepair(512,103588)).thenThrow(new BusinessException(
            "STORAGE_CONTENT_SCANNER_UNAVAILABLE","isolated scanner unavailable",HttpStatus.PRECONDITION_FAILED));
        var issue=fixture.repair();
        verify(fixture.safety).prepareForRepair(512,103588);
        verify(fixture.storage,never()).probeObject(any(),any(),any(),any());
        verify(fixture.storage,never()).mirrorNasFileToObject(any(),any(),any());
        verify(fixture.tx,never()).getTransaction(any());verify(fixture.projector,never()).project(any());
        assertThat(issue.issueCode()).isEqualTo("STORAGE_CONTENT_SCANNER_UNAVAILABLE");
    }

    @Test void failureToCloseScannedContentCannotPublishARepair() throws Exception {
        var fixture=integrityFixture();
        org.mockito.Mockito.doThrow(new java.io.IOException("isolated close failure")).when(fixture.content).close();
        fixture.repair();
        verify(fixture.tx,never()).getTransaction(any());verify(fixture.projector,never()).project(any());
    }

    @Test void aFailedRepairObjectProbeCannotReachPublication() throws Exception {
        var fixture=integrityFixture();
        when(fixture.storage.probeObject("MINIO","isolated","fixture",64L))
            .thenReturn(new StorageService.ObjectProbeResult(false,false,true,null,null,"isolated missing"));
        assertThat(fixture.repair().issueCode()).isEqualTo("STORAGE_INTEGRITY_REPAIR_VERIFY_FAILED");
        verify(fixture.tx,never()).getTransaction(any());verify(fixture.projector,never()).project(any());
    }

    @Test void mirrorWarningsDoNotPretendObjectificationIsMetadataOnly() throws Exception {
        var fixture=integrityFixture();
        java.util.List<String> warnings=ReflectionTestUtils.invokeMethod(fixture.service,"objectificationRunWarnings");
        assertThat(warnings).anyMatch(message->message.contains("NAS 正文")&&message.contains("安全检查"));
        assertThat(warnings).noneMatch(message->message.contains("不读取文件正文"));
    }

    private static IntegrityFixture integrityFixture() throws Exception {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        var assets=mock(AssetApplicationService.class);
        var storage=mock(StorageService.class);
        var tx=mock(PlatformTransactionManager.class);
        var projector=mock(ObjectifiedFileRevisionProjector.class);
        var safety=mock(NasGenerationContentSafetyVerifier.class);
        var service=new StorageMigrationApplicationService(jdbc,assets,storage,mock(AuditLogApplicationService.class),
            tx,mock(SystemRoleApplicationService.class),projector);
        service.configureGenerationContentSafety(safety);
        var file=mock(FileAssetResponse.class);
        when(file.fileId()).thenReturn(103588L);when(file.projectId()).thenReturn(512L);
        when(file.sizeBytes()).thenReturn(64L);when(file.lifecycleStatus()).thenReturn("ACTIVE");
        when(assets.getFileById(1L,103588L)).thenReturn(file);
        when(storage.defaultBucketFor("MINIO")).thenReturn("isolated");
        when(storage.probeObject("MINIO","isolated","fixture",64L))
            .thenReturn(new StorageService.ObjectProbeResult(true,true,false,64L,"etag",null));
        var content=mock(NasGenerationContentSafetyVerifier.VerifiedContent.class);
        when(content.proof()).thenReturn(new NasGenerationContentSafetyVerifier.Proof(17,3,64,1000,"a".repeat(64),Instant.now()));
        when(safety.prepareForRepair(512,103588)).thenReturn(content);
        when(storage.mirrorNasFileToObject(file,"MINIO",content)).thenReturn(new StorageService.ObjectMirrorResult(
            "MINIO","isolated","fixture","etag","a".repeat(64),"application/pdf",64L,"NAS",
            "fixture","fixture",Instant.now(),17L,1000L,3L,null));
        Object config=internalRecord("IntegrityRepairConfig",1,100L,100L);
        Object row=internalRecord("ActiveObjectRow",103588L,"fixture","current.pdf","DRAWING",64L,
            17L,"OBJECT_STORED","S3","legacy-bucket","fixture","a".repeat(64),"application/pdf",
            "NAS","fixture","fixture",64L);
        return new IntegrityFixture(service,safety,storage,tx,projector,content,config,row);
    }

    private record IntegrityFixture(StorageMigrationApplicationService service,NasGenerationContentSafetyVerifier safety,
        StorageService storage,PlatformTransactionManager tx,ObjectifiedFileRevisionProjector projector,
        NasGenerationContentSafetyVerifier.VerifiedContent content,Object config,Object row) {
        StorageObjectificationIntegrityIssue repair() {
            Object result=ReflectionTestUtils.invokeMethod(service,"repairIntegrityRow",1L,512L,"MINIO",config,row);
            return (StorageObjectificationIntegrityIssue)ReflectionTestUtils.getField(result,"issue");
        }
    }

    private static Object internalRecord(String name,Object...values) throws Exception {
        Class<?> type=Class.forName(StorageMigrationApplicationService.class.getName()+"$"+name);
        var constructor=type.getDeclaredConstructors()[0];constructor.setAccessible(true);
        return constructor.newInstance(values);
    }

    private static void run(boolean unavailable) {
        run(unavailable, true);
    }

    private static void run(boolean unavailable, boolean failedHistory) {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        var assets=mock(AssetApplicationService.class);
        var storage=mock(StorageService.class);
        var tx=mock(PlatformTransactionManager.class);
        var projector=mock(ObjectifiedFileRevisionProjector.class);
        var safety=mock(NasGenerationContentSafetyVerifier.class);
        var service=new StorageMigrationApplicationService(jdbc,assets,storage,mock(AuditLogApplicationService.class),
            tx,mock(SystemRoleApplicationService.class),projector);
        service.configureGenerationContentSafety(safety);
        var file=mock(FileAssetResponse.class);
        when(file.fileId()).thenReturn(103588L);when(file.projectId()).thenReturn(512L);
        when(file.sizeBytes()).thenReturn(64L);when(file.lifecycleStatus()).thenReturn("ACTIVE");
        when(assets.getFileById(1L,103588L)).thenReturn(file);
        var status=mock(FileStorageStatusResponse.class);when(status.objectStored()).thenReturn(true);
        when(storage.fileStorageStatus(file)).thenReturn(status);
        when(storage.sourceRequiresObjectification(103588L)).thenReturn(true);
        when(jdbc.queryForObject(any(String.class),any(MapSqlParameterSource.class),eq(Boolean.class))).thenReturn(failedHistory);
        if(unavailable) when(safety.prepare(512,103588)).thenThrow(new BusinessException(
            "STORAGE_CONTENT_SCANNER_UNAVAILABLE","Isolated scanner unavailable",HttpStatus.PRECONDITION_FAILED));
        else {
            var content=mock(NasGenerationContentSafetyVerifier.VerifiedContent.class);
            when(content.proof()).thenReturn(new NasGenerationContentSafetyVerifier.Proof(17,3,64,1000,"a".repeat(64),Instant.now()));
            when(safety.prepare(512,103588)).thenReturn(content);
            when(storage.mirrorNasFileToObject(file,"MINIO",content)).thenReturn(new StorageService.ObjectMirrorResult(
                "MINIO","isolated","fixture","fixture","b".repeat(64),"application/octet-stream",64L,
                "NAS","fixture","fixture",Instant.now(),17L,1000L,3L,null));
        }
        ReflectionTestUtils.invokeMethod(service,"processRow",1L,512L,71L,72L,103588L,"MINIO",104857600L);
        verify(safety).prepare(512,103588);
        verify(tx,never()).getTransaction(any());
        verify(projector,never()).project(any());
        if(unavailable)verify(storage,never()).mirrorNasFileToObject(any(),any());
        if(unavailable)verify(storage,never()).mirrorNasFileToObject(any(),any(),any());
    }
}
