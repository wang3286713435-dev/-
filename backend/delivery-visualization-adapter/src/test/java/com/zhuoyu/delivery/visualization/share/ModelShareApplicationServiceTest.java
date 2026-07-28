package com.zhuoyu.delivery.visualization.share;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import com.zhuoyu.delivery.visualization.share.ModelShareDtos.CreateShareRequest;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ModelShareApplicationServiceTest {

    private ModelShareRepository repository;
    private ModelShareTargetResolver targets;
    private ProjectAuthorizationApplicationService authorization;
    private ModelShareApplicationService service;

    @BeforeEach
    void setUp() {
        repository = mock(ModelShareRepository.class);
        targets = mock(ModelShareTargetResolver.class);
        authorization = mock(ProjectAuthorizationApplicationService.class);
        service = new ModelShareApplicationService(
            repository,
            targets,
            authorization,
            mock(AuditLogApplicationService.class),
            mock(StorageService.class),
            mock(GlandarStationClient.class),
            mock(ModelShareRateLimiter.class),
            "https://datahub.zhuoyusmart.top/"
        );
    }

    @Test
    void createsOpaqueFragmentLinkForExactReadyTarget() {
        var target = target();
        when(repository.findCreatorState(7L)).thenReturn(Optional.of(
            new ModelShareRepository.CreatorState(7L, "ACTIVE", "COMPANY", 4L)));
        when(targets.requireCurrentReady(503L, 99L)).thenReturn(target);
        when(repository.findActiveByTargetForUpdate(target.targetFingerprint()))
            .thenReturn(Optional.empty());
        when(repository.insertShare(anyString(), anyString(), anyString(), any(),
            anyLong(), anyLong(), any())).thenAnswer(invocation -> new ModelShareRepository.ShareRecord(
                1L, invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                503L, 99L, 12L, 33L, "a".repeat(64), "NATIVE_ARTIFACT", 44L,
                "NATIVE_GLTF", "b".repeat(64), "sample.glb", "V2", "ACTIVE",
                7L, 4L, invocation.getArgument(6), 0L
            ));

        var response = service.createOrRotate(
            7L, 503L, 99L, new CreateShareRequest(7, true));

        assertThat(response.publicUrl())
            .startsWith("https://datahub.zhuoyusmart.top/model-share/")
            .contains("#");
        assertThat(response.publicUrl()).doesNotContain("bucket", "object", "storage");
        verify(authorization).requireAllowed(
            7L, 503L, "VISUALIZATION_WORKBENCH_VIEW", "PROJECT");
        verify(authorization).requireAllowed(
            7L, 503L, "VISUALIZATION_LIGHTWEIGHT_SHARE", "PROJECT");
    }

    @Test
    void rejectsPublicExchangeAfterCreatorAuthorizationVersionChanges() {
        String secret = "test-secret";
        var share = new ModelShareRepository.ShareRecord(
            1L, "share-uuid", "public-id", ModelShareTargetResolver.sha256(secret),
            503L, 99L, 12L, 33L, "a".repeat(64), "NATIVE_ARTIFACT", 44L,
            "NATIVE_GLTF", "b".repeat(64), "sample.glb", "V2", "ACTIVE",
            7L, 4L, Instant.now().plusSeconds(3600), 0L
        );
        when(repository.findByPublicId("public-id")).thenReturn(Optional.of(share));
        when(repository.findCreatorState(7L)).thenReturn(Optional.of(
            new ModelShareRepository.CreatorState(7L, "ACTIVE", "COMPANY", 5L)));

        assertThatThrownBy(() -> service.exchange("public-id", secret, "127.0.0.1"))
            .isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getCode()).isEqualTo("MODEL_SHARE_NOT_AVAILABLE"));
    }

    @Test
    void parsesOpenEndedAndSuffixRangesWithoutLoadingWholeObject() {
        assertThat(ModelShareApplicationService.parseRange("bytes=10-19", 100))
            .isEqualTo(new ModelShareApplicationService.HttpRange(10, 10, true));
        assertThat(ModelShareApplicationService.parseRange("bytes=90-", 100))
            .isEqualTo(new ModelShareApplicationService.HttpRange(90, 10, true));
        assertThat(ModelShareApplicationService.parseRange("bytes=-8", 100))
            .isEqualTo(new ModelShareApplicationService.HttpRange(92, 8, true));
    }

    @Test
    void rejectsMultiRangeRequests() {
        assertThatThrownBy(() ->
            ModelShareApplicationService.parseRange("bytes=0-1,4-5", 100))
            .isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getStatus())
                    .isEqualTo(org.springframework.http.HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE));
    }

    private ModelShareTargetResolver.ReadyTarget target() {
        return new ModelShareTargetResolver.ReadyTarget(
            503L, 99L, 12L, 33L, "a".repeat(64), "NATIVE_ARTIFACT", 44L,
            "NATIVE_GLTF", "b".repeat(64), "sample.glb", "V2", 55L,
            null, "model/gltf-binary", 1024L
        );
    }
}
