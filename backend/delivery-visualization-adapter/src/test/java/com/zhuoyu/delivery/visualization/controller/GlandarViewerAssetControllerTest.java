package com.zhuoyu.delivery.visualization.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.application.GlandarModelOutputAccessService;
import com.zhuoyu.delivery.visualization.application.GlandarModelOutputAccessService.AuthorizedModelOutput;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient.ModelOutputAssetResult;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class GlandarViewerAssetControllerTest {

    @Test
    void everyTicketAssetRequestAuthorizesBeforeFetchingTheBoundModel() {
        GlandarModelOutputAccessService access = mock(GlandarModelOutputAccessService.class);
        GlandarStationClient station = mock(GlandarStationClient.class);
        when(access.authorizeTicket("opaque-ticket"))
            .thenReturn(new AuthorizedModelOutput(7L, 21L, 31L, "ready-model"));
        when(station.fetchModelOutputAsset("ready-model", "textures/wall.bin"))
            .thenReturn(new ModelOutputAssetResult(
                "ready-model", "textures/wall.bin", "application/octet-stream", new byte[] { 1, 2, 3 }
            ));
        MockHttpServletRequest request = new MockHttpServletRequest(
            "GET", "/api/visualization-adapter/viewer-assets/opaque-ticket/textures/wall.bin"
        );

        var response = new GlandarViewerAssetController(access, station)
            .asset("opaque-ticket", request);

        assertThat(response.getBody()).containsExactly(1, 2, 3);
        var order = inOrder(access, station);
        order.verify(access).authorizeTicket("opaque-ticket");
        order.verify(station).fetchModelOutputAsset("ready-model", "textures/wall.bin");
    }
}
