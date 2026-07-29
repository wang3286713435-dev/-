package com.zhuoyu.delivery.collaboration.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.application.CollaborationApplicationService;
import com.zhuoyu.delivery.collaboration.controller.ViewerAssetController;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import com.zhuoyu.delivery.visualization.engine.GlandarStationClient;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationLegacyViewerAssetFeatureGateTest {

    @Test
    void disabledModelAssetReturnsFeatureDisabledBeforeAuthorizationOrStorageRead() throws Exception {
        CollaborationApplicationService service = mock(CollaborationApplicationService.class);
        GlandarStationClient stationClient = mock(GlandarStationClient.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new ViewerAssetController(service, stationClient)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get(
                "/api/collaboration/viewer-assets/opaque/model/chunks/1.bin"
            ).cookie(new Cookie("ZHUOYU_COLLAB_VIEWER", "secret")))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        verifyNoInteractions(service, stationClient);
    }

    @Test
    void disabledStaticAssetReturnsFeatureDisabledBeforeAuthorizationOrStorageRead() throws Exception {
        CollaborationApplicationService service = mock(CollaborationApplicationService.class);
        GlandarStationClient stationClient = mock(GlandarStationClient.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new ViewerAssetController(service, stationClient)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(get(
                "/api/collaboration/viewer-assets/opaque/static/ThreeJsEngine/runtime.js"
            ).cookie(new Cookie("ZHUOYU_COLLAB_VIEWER", "secret")))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        verifyNoInteractions(service, stationClient);
    }
}
