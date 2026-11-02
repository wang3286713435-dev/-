package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectInitializationCurrent;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NasProjectIntakeControllerTest {
    @Test void anAuthorizedProjectWithoutARunReturnsAnExplicitNullableSummary() throws Exception {
        var principals = mock(SecurityPrincipalAccessor.class);
        var queries = mock(NasProjectIntakeQueryService.class);
        when(principals.requireCurrentPrincipal()).thenReturn(new AuthenticatedPrincipal(7L, "fixture", null));
        when(queries.current(7, 23)).thenReturn(new NasProjectInitializationCurrent(null, null, true));
        var mvc = MockMvcBuilders.standaloneSetup(new NasProjectIntakeController(principals, queries)).build();

        mvc.perform(get("/api/data-steward/nas-initialization/projects/by-id/23/current"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.canInitialize").value(true))
            .andExpect(jsonPath("$.data.currentRun").doesNotExist());
        verify(queries).current(7, 23);
    }
}
