package com.zhuoyu.delivery.visualization.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.visualization.application.GlandarModelOutputAccessService;
import com.zhuoyu.delivery.visualization.application.VisualizationAdapterApplicationService;
import com.zhuoyu.delivery.visualization.application.GlandarModelOutputAccessService.AuthorizedModelOutput;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient.ModelOutputAssetResult;
import com.zhuoyu.delivery.visualization.orchestration.NativePreviewApplicationService;
import com.zhuoyu.delivery.visualization.orchestration.ProviderCapabilityRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class GlandarLegacyModelOutputControllerTest {

    @Test
    void toolsPathRequiresCurrentPrincipalAndSameProjectJobMappingBeforeFetch() {
        SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
        GlandarModelOutputAccessService access = mock(GlandarModelOutputAccessService.class);
        GlandarStationClient station = mock(GlandarStationClient.class);
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(7L, "member", 21L);
        when(principals.requireCurrentPrincipal()).thenReturn(principal);
        when(access.authorizeLegacy(principal, "ready-model"))
            .thenReturn(new AuthorizedModelOutput(7L, 21L, 31L, "ready-model"));
        when(station.fetchModelOutputAsset("ready-model", "root.glt"))
            .thenReturn(new ModelOutputAssetResult(
                "ready-model", "root.glt", "application/octet-stream", new byte[] { 9 }
            ));
        MockHttpServletRequest request = new MockHttpServletRequest(
            "GET", "/Tools/output/model/ready-model/root.glt"
        );

        var response = new GlandarModelOutputProxyController(station, principals, access)
            .glandarModelOutputAsset("ready-model", request);

        assertThat(response.getBody()).containsExactly(9);
        var order = inOrder(principals, access, station);
        order.verify(principals).requireCurrentPrincipal();
        order.verify(access).authorizeLegacy(principal, "ready-model");
        order.verify(station).fetchModelOutputAsset("ready-model", "root.glt");
    }

    @Test
    void visualizationAdapterLegacyPathUsesTheSameProjectMappingGuard() {
        SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
        GlandarModelOutputAccessService access = mock(GlandarModelOutputAccessService.class);
        GlandarStationClient station = mock(GlandarStationClient.class);
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(7L, "member", 21L);
        when(principals.requireCurrentPrincipal()).thenReturn(principal);
        when(access.authorizeLegacy(principal, "ready-model"))
            .thenReturn(new AuthorizedModelOutput(7L, 21L, 31L, "ready-model"));
        when(station.fetchModelOutputAsset("ready-model", "root.glt"))
            .thenReturn(new ModelOutputAssetResult(
                "ready-model", "root.glt", "application/octet-stream", new byte[] { 8 }
            ));
        MockHttpServletRequest request = new MockHttpServletRequest(
            "GET", "/api/visualization-adapter/glandar/model-output/ready-model/root.glt"
        );
        VisualizationGlobalController controller = new VisualizationGlobalController(
            principals,
            mock(VisualizationAdapterApplicationService.class),
            station,
            mock(ProviderCapabilityRegistry.class),
            mock(NativePreviewApplicationService.class),
            access
        );

        var response = controller.glandarModelOutputAsset("ready-model", request);

        assertThat(response.getBody()).containsExactly(8);
        var order = inOrder(principals, access, station);
        order.verify(principals).requireCurrentPrincipal();
        order.verify(access).authorizeLegacy(principal, "ready-model");
        order.verify(station).fetchModelOutputAsset("ready-model", "root.glt");
    }
}
