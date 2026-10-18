package com.zhuoyu.delivery.integration.filedelivery;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileAccessTargetGateway;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheCoordinator;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryQuotaService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryInternalDownloadService;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareApplicationService;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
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
            mock(FileDeliveryInternalDownloadService.class)
        );

        org.assertj.core.api.Assertions.assertThat(facade.cacheUsage(42L)).isSameAs(usage);
        verify(authorization).requireAllowed(
            42L, null, "DATA_STEWARD_OBJECT_MANAGE", "PROJECT"
        );
    }
}
