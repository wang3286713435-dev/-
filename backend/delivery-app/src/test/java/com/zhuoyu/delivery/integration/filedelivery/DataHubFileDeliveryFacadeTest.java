package com.zhuoyu.delivery.integration.filedelivery;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheCoordinator;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryQuotaService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryInternalDownloadService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareApplicationService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryDownloadDecisionService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDownloadMode;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DataHubFileDeliveryFacadeTest {

    @Test
    void cacheUsageUsesTheSupportedGlobalProjectScope() {
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        FileDeliveryQuotaService quota = mock(FileDeliveryQuotaService.class);
        FileDeliveryDtos.CacheUsageSummary usage = new FileDeliveryDtos.CacheUsageSummary(
            200L, 180L, 160L, 100L, 20L, 80L, 0L
        );
        org.mockito.Mockito.when(quota.usage()).thenReturn(usage);
        DataHubFileDeliveryFacade facade = new DataHubFileDeliveryFacade(
            authorization,
            mock(UnifiedFileQueryGateway.class),
            mock(UnifiedFileAccessTargetGateway.class),
            mock(FileDeliveryCacheCoordinator.class),
            mock(FileShareApplicationService.class),
            quota,
            mock(FileDeliveryInternalDownloadService.class),
            mock(FileDeliveryDownloadDecisionService.class),
            mock(AssetApplicationService.class)
        );

        org.assertj.core.api.Assertions.assertThat(facade.cacheUsage(42L)).isSameAs(usage);
        verify(authorization).requireAllowed(
            42L, null, "DATA_STEWARD_OBJECT_MANAGE", "PROJECT"
        );
    }

    @Test
    void dataHubResolvesItsNumericFileIdBeforeDelegatingCurrentDownload() {
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        UnifiedFileQueryGateway query = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targets = mock(UnifiedFileAccessTargetGateway.class);
        FileDeliveryDownloadDecisionService decisions =
            mock(FileDeliveryDownloadDecisionService.class);
        when(targets.resolveCurrentInternal(503L, 61L)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                503L, "lfh_file", "lrh_revision", 61L, 71L
            )
        );
        when(query.detail(503L, "lfh_file")).thenReturn(detail());
        FileDeliveryDtos.UnifiedDownloadDecision expected =
            new FileDeliveryDtos.UnifiedDownloadDecision(
                "503", "lfh_file", "lrh_revision", "a".repeat(64),
                FileDeliveryDownloadMode.DIRECT, "/api/assets/ticket", "2026-08-22T05:00:00Z",
                true, null, null, "直接下载"
            );
        when(decisions.decide(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any())).thenReturn(expected);
        DataHubFileDeliveryFacade facade = new DataHubFileDeliveryFacade(
            authorization, query, targets, mock(FileDeliveryCacheCoordinator.class),
            mock(FileShareApplicationService.class), mock(FileDeliveryQuotaService.class),
            mock(FileDeliveryInternalDownloadService.class), decisions,
            mock(AssetApplicationService.class)
        );

        org.assertj.core.api.Assertions.assertThat(facade.decideDownload(
            42L, 503L, "61", "request-key-001"
        )).isSameAs(expected);
        verify(targets).resolveCurrentInternal(503L, 61L);
        verify(decisions).decide(
            org.mockito.ArgumentMatchers.argThat(command ->
                command.projectId() == 503L && command.fileId() == 61L
                    && command.revisionId() == 71L && command.userId() == 42L
                    && "DATAHUB".equals(command.sourceClient())
            ),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void dataHubHistoricalDownloadPinsTheRequestedOpaqueRevision() {
        AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        UnifiedFileQueryGateway query = mock(UnifiedFileQueryGateway.class);
        UnifiedFileAccessTargetGateway targets = mock(UnifiedFileAccessTargetGateway.class);
        FileDeliveryDownloadDecisionService decisions =
            mock(FileDeliveryDownloadDecisionService.class);
        when(targets.resolveCurrentInternal(503L, 61L)).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                503L, "lfh_file", "lrh_revision", 61L, 71L
            )
        );
        when(query.detail(503L, "lfh_file")).thenReturn(detail());
        when(targets.resolveRevision(503L, "lfh_file", "lrh_history")).thenReturn(
            new UnifiedFileAccessTargetGateway.ResolvedTarget(
                503L, "lfh_file", "lrh_history", 61L, 70L
            )
        );
        DataHubFileDeliveryFacade facade = new DataHubFileDeliveryFacade(
            authorization, query, targets, mock(FileDeliveryCacheCoordinator.class),
            mock(FileShareApplicationService.class), mock(FileDeliveryQuotaService.class),
            mock(FileDeliveryInternalDownloadService.class), decisions,
            mock(AssetApplicationService.class)
        );

        facade.decideRevisionDownload(
            42L, 503L, "61", "lrh_history", "history-key-001"
        );

        verify(decisions).decideRevision(
            org.mockito.ArgumentMatchers.argThat(command ->
                command.projectId() == 503L && command.fileId() == 61L
                    && command.revisionId() == 70L
                    && "lrh_history".equals(command.opaqueRevisionId())
                    && command.userId() == 42L
            ),
            org.mockito.ArgumentMatchers.any()
        );
    }

    private static UnifiedFileDtos.FileDetail detail() {
        return new UnifiedFileDtos.FileDetail(
            new UnifiedFileDtos.ResourceAccess(
                "503", new UnifiedFileDtos.ResourceIdentity(
                    null, null, "lfh_file", "lrh_revision", null, null, null, null
                ), "FILE", "ACTIVE", "OBJECT_STORED",
                Set.of(FileAction.VIEW, FileAction.DOWNLOAD)
            ),
            "handover.pdf", "pdf", "application/pdf", "DOCUMENT", 4096L,
            1, "V1", null, null, null, null, null, null,
            "Project root", "AVAILABLE", "NOT_APPLICABLE"
        );
    }
}
