package com.zhuoyu.delivery.mobile.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetContentGateway;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.asset.repository.FileAccessTicketRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectRepository;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.springframework.core.io.ByteArrayResource;
import org.junit.jupiter.api.Test;

class MobileUnifiedFileAccessServiceTest {

    @Test
    void currentPreviewWithExactDataHubPermissionUsesADataHubOnlySessionBinding() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway queryGateway = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targetGateway = mock(UnifiedFileAccessTargetGateway.class);
        AssetContentGateway contentGateway = mock(AssetContentGateway.class);
        RevisionObjectBindingService bindings = mock(RevisionObjectBindingService.class);
        RevisionObjectRepository objectVersions = mock(RevisionObjectRepository.class);
        FileAccessTicketRepository tickets = mock(FileAccessTicketRepository.class);
        MobileTokenCodec tokenCodec = mock(MobileTokenCodec.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-07-24T01:00:00Z"), ZoneOffset.UTC);
        var service = new MobileUnifiedFileAccessService(
            guard,
            queryGateway,
            targetGateway,
            contentGateway,
            bindings,
            objectVersions,
            tickets,
            tokenCodec,
            clock,
            audit
        );
        CurrentMobileSession current = current();
        var context = new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, null, 0L);
        var opaqueTarget = new UnifiedFileAccessTargetGateway.ResolvedTarget(
            503L,
            "lfh_file",
            "lrh_revision",
            901L,
            902L
        );
        String checksum = "a".repeat(64);
        var contentTarget = new AssetAccessSession.RevisionTarget(503L, 901L, 902L, checksum);
        var boundObject = new RevisionObjectBindingService.ResolvedRevisionObject(
            503L,
            901L,
            902L,
            checksum,
            903L,
            "application/pdf",
            2048L
        );
        when(guard.require(current, 503L, FileAction.PREVIEW)).thenReturn(context);
        when(queryGateway.detail(503L, "lfh_file")).thenReturn(detail());
        when(targetGateway.resolveCurrent(503L, "lfh_file")).thenReturn(opaqueTarget);
        when(contentGateway.resolveRevision(503L, 901L, 902L)).thenReturn(contentTarget);
        when(bindings.resolveCurrent(503L, 901L, 902L)).thenReturn(boundObject);
        when(objectVersions.findObjectVersion(901L, 903L)).thenReturn(Optional.of(
            new RevisionObjectRepository.ObjectVersionRecord(
                903L,
                901L,
                checksum,
                "application/pdf",
                2048L,
                "OBJECT_STORED",
                true,
                false,
                Instant.parse("2026-07-24T00:55:00Z")
            )
        ));
        when(tokenCodec.issue()).thenReturn("raw-mobile-ticket");
        when(tokenCodec.digest("raw-mobile-ticket")).thenReturn("ticket-digest");

        UnifiedFileDtos.FileAccessTicket result = service.issueCurrent(
            current,
            503L,
            "lfh_file",
            FileAction.PREVIEW
        );

        assertThat(result.projectId()).isEqualTo("503");
        assertThat(result.fileId()).isEqualTo("lfh_file");
        assertThat(result.revisionId()).isEqualTo("lrh_revision");
        assertThat(result.action()).isEqualTo(FileAction.PREVIEW);
        assertThat(result.contentPath())
            .isEqualTo("/api/mobile/v1/file-content/raw-mobile-ticket");
        assertThat(result.expiresAt()).isEqualTo("2026-07-24T01:05:00Z");
        assertThat(result.rangeSupported()).isTrue();
        verify(contentGateway).verifyReadable(contentTarget);
        verify(tickets).insertMobile(
            "ticket-digest",
            901L,
            503L,
            42L,
            "PREVIEW",
            "m:9::0",
            903L,
            Instant.parse("2026-07-24T01:05:00Z")
        );
    }

    @Test
    void contentReadWithExactDataHubPermissionRechecksTheSessionAndFrozenObjectVersion() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway queryGateway = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targetGateway = mock(UnifiedFileAccessTargetGateway.class);
        AssetContentGateway contentGateway = mock(AssetContentGateway.class);
        RevisionObjectBindingService bindings = mock(RevisionObjectBindingService.class);
        RevisionObjectRepository objectVersions = mock(RevisionObjectRepository.class);
        FileAccessTicketRepository tickets = mock(FileAccessTicketRepository.class);
        MobileTokenCodec tokenCodec = mock(MobileTokenCodec.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-07-24T01:02:00Z"), ZoneOffset.UTC);
        var service = new MobileUnifiedFileAccessService(
            guard,
            queryGateway,
            targetGateway,
            contentGateway,
            bindings,
            objectVersions,
            tickets,
            tokenCodec,
            clock,
            audit
        );
        CurrentMobileSession current = current();
        var context = new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, null, 0L);
        String checksum = "a".repeat(64);
        when(tokenCodec.digest("raw-mobile-ticket")).thenReturn("ticket-digest");
        when(tickets.findMobileByTicketDigest("ticket-digest")).thenReturn(Optional.of(
            new FileAccessTicketRepository.MobileAccessTicketRow(
                71L,
                901L,
                503L,
                42L,
                "PREVIEW",
                "m:9::0",
                "ACTIVE",
                "MOBILE_MINIO_ONLY",
                903L,
                Instant.parse("2026-07-24T01:05:00Z")
            )
        ));
        when(guard.require(current, 503L, FileAction.PREVIEW)).thenReturn(context);
        when(objectVersions.findObjectVersion(901L, 903L)).thenReturn(Optional.of(
            new RevisionObjectRepository.ObjectVersionRecord(
                903L,
                901L,
                checksum,
                "application/pdf",
                2048L,
                "OBJECT_STORED",
                true,
                false,
                Instant.parse("2026-07-24T00:55:00Z")
            )
        ));
        when(objectVersions.findByObjectVersion(903L)).thenReturn(Optional.of(
            new RevisionObjectRepository.BindingRecord(
                904L,
                503L,
                901L,
                902L,
                903L,
                "UPLOAD_SOURCE",
                true,
                Instant.parse("2026-07-23T00:00:00Z"),
                null
            )
        ));
        var target = new AssetAccessSession.RevisionTarget(503L, 901L, 902L, checksum);
        when(contentGateway.open(target)).thenReturn(new AssetContentGateway.OpenedContent(
            503L,
            901L,
            "施工图.pdf",
            "application/pdf",
            4L,
            new ByteArrayResource(new byte[] {1, 2, 3, 4})
        ));

        MobileUnifiedFileAccessService.AuthorizedContent content =
            service.open(current, "raw-mobile-ticket");

        assertThat(content.fileName()).isEqualTo("施工图.pdf");
        assertThat(content.contentType()).isEqualTo("application/pdf");
        assertThat(content.contentLength()).isEqualTo(4L);
        assertThat(content.dispositionType()).isEqualTo("inline");
        verify(guard).require(current, 503L, FileAction.PREVIEW);
        verify(contentGateway).open(target);
        verify(tickets).markUsed(71L);
    }

    @Test
    void explicitHistoricalRevisionTicketCannotDriftToTheCurrentRevision() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway queryGateway = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targetGateway = mock(UnifiedFileAccessTargetGateway.class);
        AssetContentGateway contentGateway = mock(AssetContentGateway.class);
        RevisionObjectBindingService bindings = mock(RevisionObjectBindingService.class);
        RevisionObjectRepository objectVersions = mock(RevisionObjectRepository.class);
        FileAccessTicketRepository tickets = mock(FileAccessTicketRepository.class);
        MobileTokenCodec tokenCodec = mock(MobileTokenCodec.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-07-24T01:00:00Z"), ZoneOffset.UTC);
        var service = new MobileUnifiedFileAccessService(
            guard,
            queryGateway,
            targetGateway,
            contentGateway,
            bindings,
            objectVersions,
            tickets,
            tokenCodec,
            clock,
            audit
        );
        CurrentMobileSession current = current();
        var context = new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 3L);
        var opaqueTarget = new UnifiedFileAccessTargetGateway.ResolvedTarget(
            503L,
            "lfh_file",
            "lrh_revision_v1",
            901L,
            912L
        );
        String checksum = "b".repeat(64);
        var contentTarget = new AssetAccessSession.RevisionTarget(503L, 901L, 912L, checksum);
        var boundObject = new RevisionObjectBindingService.ResolvedRevisionObject(
            503L,
            901L,
            912L,
            checksum,
            913L,
            "application/pdf",
            1024L
        );
        when(guard.require(current, 503L, FileAction.DOWNLOAD)).thenReturn(context);
        when(queryGateway.detail(503L, "lfh_file")).thenReturn(detail());
        when(targetGateway.resolveRevision(503L, "lfh_file", "lrh_revision_v1"))
            .thenReturn(opaqueTarget);
        when(contentGateway.resolveRevision(503L, 901L, 912L)).thenReturn(contentTarget);
        when(bindings.resolveCurrent(503L, 901L, 912L)).thenReturn(boundObject);
        when(objectVersions.findObjectVersion(901L, 913L)).thenReturn(Optional.of(
            new RevisionObjectRepository.ObjectVersionRecord(
                913L,
                901L,
                checksum,
                "application/pdf",
                1024L,
                "OBJECT_STORED",
                false,
                false,
                Instant.parse("2026-07-24T00:55:00Z")
            )
        ));
        when(tokenCodec.issue()).thenReturn("raw-revision-ticket");
        when(tokenCodec.digest("raw-revision-ticket")).thenReturn("revision-ticket-digest");

        UnifiedFileDtos.FileAccessTicket result = service.issueRevision(
            current,
            503L,
            "lfh_file",
            "lrh_revision_v1",
            FileAction.DOWNLOAD
        );

        assertThat(result.revisionId()).isEqualTo("lrh_revision_v1");
        assertThat(result.action()).isEqualTo(FileAction.DOWNLOAD);
        verify(targetGateway).resolveRevision(503L, "lfh_file", "lrh_revision_v1");
        verify(tickets).insertMobile(
            "revision-ticket-digest",
            901L,
            503L,
            42L,
            "DOWNLOAD",
            "m:9:8:3",
            913L,
            Instant.parse("2026-07-24T01:05:00Z")
        );
    }

    @Test
    void expiredTicketIsClosedBeforeAnyProjectOrObjectAccess() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway queryGateway = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targetGateway = mock(UnifiedFileAccessTargetGateway.class);
        AssetContentGateway contentGateway = mock(AssetContentGateway.class);
        RevisionObjectBindingService bindings = mock(RevisionObjectBindingService.class);
        RevisionObjectRepository objectVersions = mock(RevisionObjectRepository.class);
        FileAccessTicketRepository tickets = mock(FileAccessTicketRepository.class);
        MobileTokenCodec tokenCodec = mock(MobileTokenCodec.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-07-24T01:06:00Z"), ZoneOffset.UTC);
        var service = new MobileUnifiedFileAccessService(
            guard,
            queryGateway,
            targetGateway,
            contentGateway,
            bindings,
            objectVersions,
            tickets,
            tokenCodec,
            clock,
            audit
        );
        when(tokenCodec.digest("expired-ticket")).thenReturn("expired-digest");
        when(tickets.findMobileByTicketDigest("expired-digest")).thenReturn(Optional.of(
            new FileAccessTicketRepository.MobileAccessTicketRow(
                71L,
                901L,
                503L,
                42L,
                "PREVIEW",
                "m:9:8:3",
                "ACTIVE",
                "MOBILE_MINIO_ONLY",
                903L,
                Instant.parse("2026-07-24T01:05:00Z")
            )
        ));

        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.open(current(), "expired-ticket")
        ).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("MOBILE_FILE_ACCESS_INVALID"));

        verify(tickets).markExpired(71L);
        verify(guard, never()).require(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
        verify(contentGateway, never()).open(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void ticketFromAnotherMobileSessionCannotBeReplayed() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway queryGateway = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targetGateway = mock(UnifiedFileAccessTargetGateway.class);
        AssetContentGateway contentGateway = mock(AssetContentGateway.class);
        RevisionObjectBindingService bindings = mock(RevisionObjectBindingService.class);
        RevisionObjectRepository objectVersions = mock(RevisionObjectRepository.class);
        FileAccessTicketRepository tickets = mock(FileAccessTicketRepository.class);
        MobileTokenCodec tokenCodec = mock(MobileTokenCodec.class);
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-07-24T01:02:00Z"), ZoneOffset.UTC);
        var service = new MobileUnifiedFileAccessService(
            guard,
            queryGateway,
            targetGateway,
            contentGateway,
            bindings,
            objectVersions,
            tickets,
            tokenCodec,
            clock,
            audit
        );
        CurrentMobileSession otherSession = new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L),
            new MobileSessionIdentity(10L, "wx-device-2")
        );
        var context = new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 3L);
        when(tokenCodec.digest("session-bound-ticket")).thenReturn("session-bound-digest");
        when(tickets.findMobileByTicketDigest("session-bound-digest")).thenReturn(Optional.of(
            new FileAccessTicketRepository.MobileAccessTicketRow(
                71L,
                901L,
                503L,
                42L,
                "DOWNLOAD",
                "m:9:8:3",
                "ACTIVE",
                "MOBILE_MINIO_ONLY",
                903L,
                Instant.parse("2026-07-24T01:05:00Z")
            )
        ));
        when(guard.require(otherSession, 503L, FileAction.DOWNLOAD)).thenReturn(context);

        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.open(otherSession, "session-bound-ticket")
        ).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_RESOURCE_NOT_FOUND"));

        verify(contentGateway, never()).open(org.mockito.ArgumentMatchers.any());
    }

    private UnifiedFileDtos.FileDetail detail() {
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503",
                new UnifiedFileDtos.ResourceIdentity(
                    null,
                    "ldh_parent",
                    "lfh_file",
                    "lrh_revision",
                    null,
                    null,
                    null,
                    null
                ),
                "FILE",
                "ACTIVE",
                "OBJECT_STORED",
                Set.of(FileAction.VIEW, FileAction.PREVIEW, FileAction.DOWNLOAD)
            ),
            "施工图.pdf",
            "pdf",
            "application/pdf",
            "DOCUMENT",
            2048L,
            2,
            "V2",
            "ARCH",
            "DRAWING",
            "2026-07-23T00:00:00Z",
            "2026-07-24T00:00:00Z",
            "创建人",
            "修改人",
            "项目根目录/施工图.pdf",
            "AVAILABLE",
            "NOT_APPLICABLE"
        );
    }

    private CurrentMobileSession current() {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
    }
}
