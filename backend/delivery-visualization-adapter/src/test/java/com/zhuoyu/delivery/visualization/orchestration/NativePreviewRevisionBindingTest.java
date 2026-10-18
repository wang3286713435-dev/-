package com.zhuoyu.delivery.visualization.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.domain.PermissionGrant;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.FileResourceResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService.FixedContent;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.StorageService.StoredResource;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewDtos.ConversionJobCreateRequest;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewRepository.ConversionJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService.RevisionPreviewSource;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

class NativePreviewRevisionBindingTest {

    @Test
    void nativeJobUsesCurrentBusinessRevisionAndItsFixedObject() {
        NativePreviewRepository repository = mock(NativePreviewRepository.class);
        FileResourceApplicationService files = mock(FileResourceApplicationService.class);
        AssetApplicationService assets = mock(AssetApplicationService.class);
        PermissionRepository permissions = mock(PermissionRepository.class);
        RevisionPreviewSourceService revisionSources = mock(RevisionPreviewSourceService.class);
        RevisionContentAccessService revisionContent = mock(RevisionContentAccessService.class);
        FileResourceResponse file = mock(FileResourceResponse.class);
        FileAssetResponse asset = mock(FileAssetResponse.class);
        String checksum = "a".repeat(64);
        byte[] glb = validGlb();
        RevisionPreviewSource source = new RevisionPreviewSource(
            503L, 900L, 31L, 701L, 801L, checksum, "model/gltf-binary", (long) glb.length, Instant.now());
        StoredResource stored = new StoredResource(new ByteArrayResource(glb), "model/gltf-binary",
            (long) glb.length, "MINIO", "OBJECT_STORED", "OBJECT_STORAGE",
            false, null, "AVAILABLE", true, "ready");

        when(file.assetUuid()).thenReturn("asset-uuid");
        when(file.originalName()).thenReturn("model.glb");
        when(asset.fileName()).thenReturn("model.glb");
        when(files.requireFile(503L, 900L)).thenReturn(file);
        when(assets.getFileByIdForDisplay(7L, 900L)).thenReturn(asset);
        when(permissions.findByUserAndProject(7L, 503L))
            .thenReturn(List.of(new PermissionGrant("DATA_STEWARD_MODEL_MANAGE", "manage")));
        when(revisionSources.resolveCurrent(503L, 900L)).thenReturn(Optional.of(source));
        when(revisionContent.openRevision(503L, 900L, 31L, checksum))
            .thenReturn(new FixedContent(503L, 900L, 31L, 701L, checksum, stored));
        when(repository.findJobByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(repository.insertJob(eq(503L), eq(900L), eq("asset-uuid"), eq(701L), eq(31L),
            eq("QUICK_3D"), eq("NATIVE_GLTF"), anyString(), eq(7L))).thenReturn(41L);
        when(repository.nextAttemptNo(41L)).thenReturn(1);
        when(repository.insertAttempt(41L, "NATIVE_GLTF", 1, 7L)).thenReturn(51L);
        when(repository.upsertNativeDerivative(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(61L);
        when(repository.upsertNativeArtifact(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(71L);
        when(repository.findJob(503L, 41L)).thenReturn(Optional.of(job(31L)));
        when(repository.listArtifactsForJob(41L)).thenReturn(List.of());
        when(repository.listAttempts(41L)).thenReturn(List.of());

        NativePreviewApplicationService service = new NativePreviewApplicationService(
            repository, files, assets, mock(StorageService.class), permissions,
            mock(ProjectAccessApplicationService.class), mock(AuditLogApplicationService.class),
            new ObjectMapper(), mock(BlenderProviderService.class), revisionSources, revisionContent);

        var result = service.createOrReuse(7L, 503L, 900L,
            new ConversionJobCreateRequest(true, PreviewProfile.QUICK_3D, PreviewProviderId.NATIVE_GLTF));

        assertThat(result.jobId()).isEqualTo(41L);
        verify(repository).insertJob(eq(503L), eq(900L), eq("asset-uuid"), eq(701L), eq(31L),
            eq("QUICK_3D"), eq("NATIVE_GLTF"), anyString(), eq(7L));
        verify(revisionContent).openRevision(503L, 900L, 31L, checksum);
    }

    private static ConversionJobRecord job(Long revisionId) {
        return new ConversionJobRecord(41L, 503L, 900L, "asset-uuid", 701L, revisionId,
            "GLB", "QUICK_3D", "NATIVE_GLTF", "READY", 100, 1, 1, "key",
            null, null, 7L, Instant.now(), null, null, Instant.now(), Instant.now());
    }

    private static byte[] validGlb() {
        byte[] bytes = new byte[12];
        bytes[0] = 'g';
        bytes[1] = 'l';
        bytes[2] = 'T';
        bytes[3] = 'F';
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 2).putInt(8, bytes.length);
        return bytes;
    }
}
