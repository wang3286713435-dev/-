package com.zhuoyu.delivery.collaboration.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService.AuthorizedViewerAsset;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient.ModelOutputAssetResult;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient.StaticAssetResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class ViewerAssetControllerTest {

    @Test
    void modelProxyAuthorizesCookieThenReturnsCorrectByteRangeWithoutCaching() {
        CollaborationApplicationService service = mock(CollaborationApplicationService.class);
        GlandarStationClient station = mock(GlandarStationClient.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setViewerEnabled(true);
        ViewerAssetController controller = new ViewerAssetController(service, station, properties);
        when(service.authorizeViewerAsset("opaque", "secret"))
            .thenReturn(new AuthorizedViewerAsset(503L, 12L, "ctower-ready"));
        when(station.fetchModelOutputAsset("ctower-ready", "chunks/1.bin"))
            .thenReturn(new ModelOutputAssetResult(
                "ctower-ready", "chunks/1.bin", "application/octet-stream", new byte[] {0, 1, 2, 3, 4, 5}
            ));
        MockHttpServletRequest request = new MockHttpServletRequest(
            "GET", "/api/collaboration/viewer-assets/opaque/model/chunks/1.bin"
        );
        request.addHeader(HttpHeaders.RANGE, "bytes=2-4");

        var response = controller.modelAsset("opaque", "secret", request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE)).isEqualTo("bytes 2-4/6");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store", "no-cache");
        assertThat(response.getHeaders().getFirst(HttpHeaders.PRAGMA)).isEqualTo("no-cache");
        assertThat(response.getBody()).containsExactly(2, 3, 4);
        verify(service).authorizeViewerAsset("opaque", "secret");
        verify(station).fetchModelOutputAsset("ctower-ready", "chunks/1.bin");
    }

    @Test
    void enabledStaticProxyAuthorizesCookieAndReturnsEngineAsset() {
        CollaborationApplicationService service = mock(CollaborationApplicationService.class);
        GlandarStationClient station = mock(GlandarStationClient.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setViewerEnabled(true);
        ViewerAssetController controller = new ViewerAssetController(service, station, properties);
        when(station.fetchStaticAsset("ThreeJsEngine/runtime.js"))
            .thenReturn(new StaticAssetResult(
                "ThreeJsEngine/runtime.js",
                "application/javascript",
                new byte[] {1, 2, 3}
            ));
        MockHttpServletRequest request = new MockHttpServletRequest(
            "GET", "/api/collaboration/viewer-assets/opaque/static/ThreeJsEngine/runtime.js"
        );

        var response = controller.staticAsset("opaque", "secret", request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsExactly(1, 2, 3);
        verify(service).authorizeViewerAsset("opaque", "secret");
        verify(station).fetchStaticAsset("ThreeJsEngine/runtime.js");
    }
}
