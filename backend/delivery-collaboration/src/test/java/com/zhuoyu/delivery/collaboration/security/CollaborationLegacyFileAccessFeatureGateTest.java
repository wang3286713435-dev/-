package com.zhuoyu.delivery.collaboration.security;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetAccessService;
import com.zhuoyu.delivery.collaboration.assetaccess.controller.AssetContentController;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationLegacyFileAccessFeatureGateTest {

    @ParameterizedTest(name = "POST {0}")
    @MethodSource("legacyTicketRoutes")
    void disabledTicketRoutesFailBeforeAssetAuthorizationOrContentResolution(String uri) throws Exception {
        AssetAccessService service = mock(AssetAccessService.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new AssetContentController(service)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mockMvc.perform(post(uri).header("X-Collaboration-Session", "workspace"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"))
            .andExpect(header().doesNotExist(HttpHeaders.CONTENT_RANGE));

        verifyNoInteractions(service);
    }

    private static Stream<String> legacyTicketRoutes() {
        return Stream.of(
            "/api/collaboration/projects/503/files/88/preview-tickets",
            "/api/collaboration/projects/503/files/88/download-tickets",
            "/api/collaboration/projects/503/files/88/versions/91/preview-tickets",
            "/api/collaboration/projects/503/files/88/versions/91/download-tickets"
        );
    }
}
