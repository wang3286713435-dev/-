package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SameContentReadRepairControllerTest {

    @Test
    void exactPreviewRouteIsProjectScopedAndNeverCacheable() throws Exception {
        var principal = mock(AuthenticatedPrincipal.class);
        when(principal.userId()).thenReturn(7L);
        var principals = mock(SecurityPrincipalAccessor.class);
        when(principals.requireCurrentPrincipal()).thenReturn(principal);
        var service = mock(SameContentReadRepairApplicationService.class);
        when(service.preview(eq(505L), eq(7L), any())).thenReturn(null);
        var mvc = MockMvcBuilders.standaloneSetup(new SameContentReadRepairController(principals, service)).build();

        mvc.perform(post("/api/data-steward/projects/505/file-read-repairs:preview")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"requestId\":\"58e774b1-67f1-45e8-9ff9-fe513b981fa3\",\"fileId\":100,\"targetObjectVersionId\":701}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"));
    }
}
