package com.zhuoyu.delivery.mobile.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheCoordinator;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryInternalDownloadService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryDownloadDecisionService;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryShareState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MobileFileDeliveryServiceTest {

    private static final UUID PREPARATION_ID =
        UUID.fromString("00000000-0000-0000-0000-000000000091");

    @Test
    void preparesTheCurrentOpaqueRevisionThroughTheSharedCoordinator() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.DOWNLOAD))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.query.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail(Set.of(FileAction.VIEW, FileAction.DOWNLOAD)));
        var target = target("lrh_revision_opaque", 7001L);
        when(fixture.targets.resolveCurrent(503L, "lfh_file_opaque"))
            .thenReturn(target);
        when(fixture.coordinator.prepareCurrent(503L, 6001L, 7001L, 42L))
            .thenReturn(preparation(7001L));

        var result = fixture.service.prepare(
            fixture.current,
            503L,
            "lfh_file_opaque"
        );

        assertThat(result.fileId()).isEqualTo("lfh_file_opaque");
        assertThat(result.revisionId()).isEqualTo("lrh_revision_opaque");
        assertThat(result.checksum()).isEqualTo("a".repeat(64));
        verify(fixture.coordinator).prepareCurrent(503L, 6001L, 7001L, 42L);
    }

    @Test
    void rejectsAResourceWhoseAuthoritativeActionsDoNotAllowDownload() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.DOWNLOAD))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.query.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail(Set.of(FileAction.VIEW)));

        assertThatThrownBy(() -> fixture.service.prepare(
            fixture.current,
            503L,
            "lfh_file_opaque"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_ACTION_FORBIDDEN"));

        verify(fixture.coordinator, never()).prepareCurrent(503L, 6001L, 7001L, 42L);
    }

    @Test
    void readsStatusOnlyAfterResolvingTheFixedInternalRevisionBackToOpaqueIds() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.DOWNLOAD))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.coordinator.read(503L, PREPARATION_ID)).thenReturn(preparation(7001L));
        when(fixture.targets.resolveInternal(503L, 6001L, 7001L))
            .thenReturn(target("lrh_revision_opaque", 7001L));

        var result = fixture.service.read(fixture.current, 503L, PREPARATION_ID.toString());

        assertThat(result.preparationId()).isEqualTo(PREPARATION_ID.toString());
        assertThat(result.fileId()).isEqualTo("lfh_file_opaque");
        assertThat(result.revisionId()).isEqualTo("lrh_revision_opaque");
    }

    @Test
    void failsClosedWhenTheCurrentRevisionChangesDuringPreparation() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.DOWNLOAD))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.query.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail(Set.of(FileAction.VIEW, FileAction.DOWNLOAD)));
        when(fixture.targets.resolveCurrent(503L, "lfh_file_opaque"))
            .thenReturn(target("lrh_revision_opaque", 7001L))
            .thenReturn(target("lrh_new_revision", 7002L));
        when(fixture.coordinator.prepareCurrent(503L, 6001L, 7001L, 42L))
            .thenReturn(preparation(7001L));

        assertThatThrownBy(() -> fixture.service.prepare(
            fixture.current,
            503L,
            "lfh_file_opaque"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SOURCE_VERSION_CHANGED"));
    }

    @Test
    void createsAShareOnlyThroughTheSharedServiceWithOpaqueFixedRevision() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.SHARE))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.query.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail(Set.of(FileAction.VIEW, FileAction.DOWNLOAD, FileAction.SHARE)));
        when(fixture.targets.resolveCurrent(503L, "lfh_file_opaque"))
            .thenReturn(target("lrh_revision_opaque", 7001L));
        FileDeliveryDtos.ShareGrant grant = new FileDeliveryDtos.ShareGrant(
            "opaque-share", "503", "lfh_file_opaque", "lrh_revision_opaque",
            "a".repeat(64), "handover.pdf", 1024L, "application/pdf",
            "2026-08-14T00:00:00Z", 10, 0, FileDeliveryShareState.PENDING_CACHE,
            FileDeliveryCacheState.QUEUED, "2026-08-11T00:00:00Z"
        );
        when(fixture.shares.create(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDtos.ShareCreateResult(
                grant, "https://download.example/s/opaque", "123456"
            )
        );

        var result = fixture.service.createShare(
            fixture.current, 503L, "lfh_file_opaque",
            new FileDeliveryDtos.ShareCreateRequest(
                "lrh_revision_opaque", "a".repeat(64), 3, 10
            )
        );

        assertThat(result.grant().revisionId()).isEqualTo("lrh_revision_opaque");
        assertThat(result.extractCode()).isEqualTo("123456");
        verify(fixture.guard).require(fixture.current, 503L, FileAction.SHARE);
        verify(fixture.shares).create(org.mockito.ArgumentMatchers.argThat(command ->
            command.projectId() == 503L
                && command.internalFileId() == 6001L
                && command.internalRevisionId() == 7001L
                && "lfh_file_opaque".equals(command.opaqueFileId())
                && "lrh_revision_opaque".equals(command.opaqueRevisionId())
        ));
    }

    @Test
    void resolvesAReusableShareOnlyForTheAuthoritativeFixedRevision() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.SHARE))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.query.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail(Set.of(FileAction.VIEW, FileAction.DOWNLOAD, FileAction.SHARE)));
        when(fixture.targets.resolveCurrent(503L, "lfh_file_opaque"))
            .thenReturn(target("lrh_revision_opaque", 7001L));
        FileDeliveryDtos.ShareGrant grant = new FileDeliveryDtos.ShareGrant(
            "opaque-share", "503", "lfh_file_opaque", "lrh_revision_opaque",
            "a".repeat(64), "handover.pdf", 1024L, "application/pdf",
            "2026-08-14T00:00:00Z", 10, 0, FileDeliveryShareState.ACTIVE,
            FileDeliveryCacheState.READY, "2026-08-11T00:00:00Z"
        );
        when(fixture.shares.resolve(org.mockito.ArgumentMatchers.any())).thenReturn(
            new FileDeliveryDtos.ShareResolveResult(
                grant, "https://download.example/s/opaque", "123456", true
            )
        );

        var result = fixture.service.resolveShare(
            fixture.current, 503L, "lfh_file_opaque",
            new FileDeliveryDtos.ShareCreateRequest(
                "lrh_revision_opaque", "a".repeat(64), 7, 10
            ),
            "share-resolve-1"
        );

        assertThat(result.reused()).isTrue();
        assertThat(result.extractCode()).isEqualTo("123456");
        verify(fixture.shares).resolve(org.mockito.ArgumentMatchers.argThat(command ->
            command.projectId() == 503L
                && command.internalFileId() == 6001L
                && command.internalRevisionId() == 7001L
                && "share-resolve-1".equals(command.idempotencyKey())
        ));
    }

    @Test
    void mobileDelegatesCurrentDownloadToTheSharedDecisionService() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.DOWNLOAD))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.query.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail(Set.of(FileAction.VIEW, FileAction.DOWNLOAD)));
        when(fixture.targets.resolveCurrent(503L, "lfh_file_opaque"))
            .thenReturn(target("lrh_revision_opaque", 7001L));
        FileDeliveryDtos.UnifiedDownloadDecision expected =
            new FileDeliveryDtos.UnifiedDownloadDecision(
                "503", "lfh_file_opaque", "lrh_revision_opaque", "a".repeat(64),
                com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDownloadMode.DIRECT,
                "/api/mobile/v1/file-content/ticket", "2026-08-22T05:00:00Z",
                true, null, null, "直接下载"
            );
        when(fixture.decisions.decide(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any())).thenReturn(expected);

        assertThat(fixture.service.decideDownload(
            fixture.current, 503L, "lfh_file_opaque", "request-key-001"
        )).isSameAs(expected);
        verify(fixture.decisions).decide(
            org.mockito.ArgumentMatchers.argThat(command ->
                command.projectId() == 503L && command.fileId() == 6001L
                    && command.revisionId() == 7001L && command.userId() == 42L
                    && "MOBILE".equals(command.sourceClient())
            ),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void mobileHistoricalDownloadPinsTheRequestedOpaqueRevision() {
        Fixture fixture = new Fixture();
        when(fixture.guard.require(fixture.current, 503L, FileAction.DOWNLOAD))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(fixture.query.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail(Set.of(FileAction.VIEW, FileAction.DOWNLOAD)));
        when(fixture.targets.resolveRevision(
            503L, "lfh_file_opaque", "lrh_history"
        )).thenReturn(target("lrh_history", 7000L));

        fixture.service.decideRevisionDownload(
            fixture.current, 503L, "lfh_file_opaque", "lrh_history", "history-key-001"
        );

        verify(fixture.decisions).decideRevision(
            org.mockito.ArgumentMatchers.argThat(command ->
                command.projectId() == 503L && command.fileId() == 6001L
                    && command.revisionId() == 7000L
                    && "lrh_history".equals(command.opaqueRevisionId())
                    && command.userId() == 42L
            ),
            org.mockito.ArgumentMatchers.any()
        );
    }

    private static UnifiedFileAccessTargetGateway.ResolvedTarget target(
        String revisionId,
        long internalRevisionId
    ) {
        return new UnifiedFileAccessTargetGateway.ResolvedTarget(
            503L,
            "lfh_file_opaque",
            revisionId,
            6001L,
            internalRevisionId
        );
    }

    private static UnifiedFileDtos.FileDetail detail(Set<FileAction> actions) {
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    null, "ldh_root", "lfh_file_opaque", "lrh_revision_opaque",
                    null, null, null, null
                ),
                "FILE",
                "ACTIVE",
                "OBJECT_STORED",
                actions
            ),
            "handover.pdf", "pdf", "application/pdf", "DOCUMENT", 1024L, 1,
            "V1", null, null, "2026-08-11T00:00:00Z", "2026-08-11T00:00:00Z",
            "Employee", "Employee", "Project root", "AVAILABLE", "NOT_APPLICABLE"
        );
    }

    private static FileDeliveryCacheCoordinator.Preparation preparation(long revisionId) {
        return new FileDeliveryCacheCoordinator.Preparation(
            PREPARATION_ID,
            503L,
            6001L,
            "12345678-1234-4234-9234-1234567890ab",
            revisionId,
            "a".repeat(64),
            FileDeliveryPreparationState.QUEUED,
            false,
            0L,
            1024L,
            0,
            null,
            Instant.parse("2026-08-11T00:00:00Z"),
            Instant.parse("2026-08-11T00:00:00Z")
        );
    }

    private static final class Fixture {
        private final MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        private final UnifiedFileQueryGateway query = mock(UnifiedFileQueryGateway.class);
        private final UnifiedFileAccessTargetGateway targets =
            mock(UnifiedFileAccessTargetGateway.class);
        private final FileDeliveryCacheCoordinator coordinator =
            mock(FileDeliveryCacheCoordinator.class);
        private final FileShareApplicationService shares =
            mock(FileShareApplicationService.class);
        private final FileDeliveryInternalDownloadService downloads =
            mock(FileDeliveryInternalDownloadService.class);
        private final FileDeliveryDownloadDecisionService decisions =
            mock(FileDeliveryDownloadDecisionService.class);
        private final MobileUnifiedFileAccessService directAccess =
            mock(MobileUnifiedFileAccessService.class);
        private final CurrentMobileSession current = new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
        private final MobileFileDeliveryService service = new MobileFileDeliveryService(
            guard,
            query,
            targets,
            coordinator,
            shares,
            downloads,
            decisions,
            directAccess
        );
    }
}
