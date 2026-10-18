package com.zhuoyu.delivery.integration.bimlw;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.PublicViewerContext;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ViewerCapability;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareService;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PublicBimLwPreviewControllerTest {

    @Test
    void exchangeKeepsTheBearerOutOfTheBodyAndSetsASecureHostCookie() throws Exception {
        BimLwPreviewShareService service = mock(BimLwPreviewShareService.class);
        String shareToken = "a".repeat(43);
        String sessionToken = "b".repeat(43);
        PublicViewerContext context = new PublicViewerContext(
            "C塔模型", "V1", Instant.now().plusSeconds(3600),
            ReadinessLevel.INTERACTIVE_READY, Set.of(ViewerCapability.PICK)
        );
        when(service.exchange(shareToken)).thenReturn(
            new BimLwPreviewShareService.PublicExchange(
                sessionToken, Instant.now().plusSeconds(600), context
            )
        );
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new PublicBimLwPreviewController(service)
        ).build();

        mvc.perform(post("/api/public/bim-lw/model-preview/shares:exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsBytes(
                    java.util.Map.of("shareToken", shareToken)
                )))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString(
                BimLwPreviewShareService.COOKIE_NAME + "=" + sessionToken
            )))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Secure")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
            .andExpect(content().string(not(containsString(sessionToken))))
            .andExpect(content().string(not(containsString(shareToken))))
            .andExpect(jsonPath("$.data.modelName").value("C塔模型"))
            .andExpect(jsonPath("$.data.versionLabel").value("V1"));

        verify(service).exchange(shareToken);
    }
}
