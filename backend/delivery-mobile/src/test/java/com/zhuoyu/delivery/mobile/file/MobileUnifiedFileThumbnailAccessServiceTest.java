package com.zhuoyu.delivery.mobile.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailAccessCoordinator;
import com.zhuoyu.delivery.datasteward.thumbnail.FileThumbnailTarget;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason;
import com.zhuoyu.delivery.shared.contract.file.FileThumbnailSource;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.EnumSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MobileUnifiedFileThumbnailAccessServiceTest {

    private final MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
    private final UnifiedFileQueryGateway queries = mock(UnifiedFileQueryGateway.class);
    private final UnifiedFileAccessTargetGateway targets =
        mock(UnifiedFileAccessTargetGateway.class);
    private final FileThumbnailAccessCoordinator coordinator =
        mock(FileThumbnailAccessCoordinator.class);
    private MobileUnifiedFileThumbnailAccessService service;

    @BeforeEach
    void setUp() {
        service = new MobileUnifiedFileThumbnailAccessService(
            guard, queries, targets, coordinator
        );
        when(guard.require(any(), any(), any())).thenReturn(
            new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 9L, 3L)
        );
    }

    @Test
    void usesTheSameCurrentRevisionThumbnailAndMobileProjectGuard() {
        when(queries.detail(503L, "lfh_file")).thenReturn(detail(false));
        when(targets.resolveCurrent(503L, "lfh_file")).thenReturn(target());
        when(coordinator.issue(any())).thenReturn(new FileThumbnailAccessCoordinator
            .IssuedThumbnailTicket("opaque", internalTarget(), Instant.parse("2026-08-17T12:05:00Z")));

        UnifiedFileDtos.ThumbnailAccessTicket ticket = service.issue(
            current(), 503L, "lfh_file"
        );

        assertThat(ticket.contentPath()).isEqualTo(
            "/api/mobile/v1/projects/503/files-v2/files/lfh_file/thumbnail-content/opaque"
        );
        verify(guard).require(current(), 503L, FileAction.PREVIEW);
    }

    @Test
    void refusesWhenTheMobileProjectGuardDeniesPreviewPermission() {
        when(guard.require(any(), any(), any())).thenThrow(new BusinessException(
            "FILE_ACTION_FORBIDDEN", "当前项目角色无权预览该文件",
            org.springframework.http.HttpStatus.FORBIDDEN
        ));

        assertThatThrownBy(() -> service.issue(current(), 503L, "lfh_file"))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("FILE_ACTION_FORBIDDEN")
            );
    }

    private static CurrentMobileSession current() {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L, 1L),
            new MobileSessionIdentity(8L, "device")
        );
    }

    private static UnifiedFileAccessTargetGateway.ResolvedTarget target() {
        return new UnifiedFileAccessTargetGateway.ResolvedTarget(
            503L, "lfh_file", "lrh_revision", 41L, 71L
        );
    }

    private static FileThumbnailTarget internalTarget() {
        return new FileThumbnailTarget(
            503L, 41L, 71L, 81L, 91L, FileThumbnailSource.BIM_LIGHTWEIGHT,
            101L, "image/png", "a".repeat(64), 512L, 320, 180,
            Instant.parse("2026-08-17T12:00:00Z")
        );
    }

    private static UnifiedFileDtos.FileDetail detail(boolean preview) {
        EnumSet<FileAction> actions = EnumSet.of(FileAction.VIEW);
        if (preview) {
            actions.add(FileAction.PREVIEW);
        }
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    "ldh_root", null, "lfh_file", "lrh_revision",
                    null, null, null, null
                ),
                "FILE", "ACTIVE", "OBJECT_STORED", FileAvailabilityReason.AVAILABLE,
                actions, 1L
            ),
            "model.ifc", "ifc", "application/ifc", "MODEL", 512L, 1, "V1",
            null, null, null, null, null, null, "项目根目录", "AVAILABLE", "READY",
            new UnifiedFileDtos.ThumbnailSummary(
                FileThumbnailSource.BIM_LIGHTWEIGHT, "lrh_revision", "image/png",
                320, 180, "2026-08-17T12:00:00Z"
            )
        );
    }
}
