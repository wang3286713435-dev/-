package com.zhuoyu.delivery.datasteward.storage;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileStorageStatusResponse;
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

    private static void run(boolean unavailable) {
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
        when(jdbc.queryForObject(any(String.class),any(MapSqlParameterSource.class),eq(Boolean.class))).thenReturn(true);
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
