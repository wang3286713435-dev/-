package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NasCopyCleanupControllerTest {
    private static final String BASE = "/api/data-steward/storage-copy-cleanup";
    private final SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
    private final NasCopyCleanupApplicationService service = mock(NasCopyCleanupApplicationService.class);

    @Test void malformedRequestsAndAuthorizationFailuresAreNoStoreAndDoNotLeakExceptions() throws Exception {
        when(principals.requireCurrentPrincipal()).thenReturn(new AuthenticatedPrincipal(7L, "fixture", null));
        var mvc = MockMvcBuilders.standaloneSetup(new NasCopyCleanupController(principals, service)).build();
        mvc.perform(post(BASE + "/plans").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("NAS_COPY_REQUEST_INVALID"));
        verifyNoInteractions(service);
        when(service.get(7L, "fixture-plan", null, 50)).thenThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
            "FORBIDDEN", "denied", org.springframework.http.HttpStatus.FORBIDDEN));
        mvc.perform(get(BASE + "/plans/fixture-plan")).andExpect(status().isForbidden())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        doThrow(new IllegalStateException("s3://private/secret")).when(service).get(7L, "fixture-plan", null, 50);
        mvc.perform(get(BASE + "/plans/fixture-plan")).andExpect(status().isInternalServerError())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("NAS_COPY_SERVICE_UNAVAILABLE"))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("s3://"))));
    }

    @Test void readAndBoundedCommandsKeepTheirOwnBindingsAndNoStore() throws Exception {
        when(principals.requireCurrentPrincipal()).thenReturn(new AuthenticatedPrincipal(7L, "fixture", null));
        var mvc = MockMvcBuilders.standaloneSetup(new NasCopyCleanupController(principals, service)).build();
        String plan = "ncp_00000000-0000-0000-0000-000000000001";
        mvc.perform(get(BASE + "/plans/" + plan).param("afterSequence", "2").param("limit", "3"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        verify(service).get(7L, plan, 2L, 3);
        for (String operation : List.of("execute", "retry", "pause")) {
            mvc.perform(post(BASE + "/plans/" + plan + ":" + operation)
                .header("Idempotency-Key", "fixture-" + operation).contentType(MediaType.APPLICATION_JSON)
                .content("{\"manifestSha256\":\"" + "a".repeat(64) + "\",\"expectedRowVersion\":2"
                    + (operation.equals("pause") ? "}" : ",\"limit\":1}")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        }
        var command = new NasCopyCleanupDtos.CommandRequest("a".repeat(64), 2L, 1);
        verify(service).execute(7L, plan, command, "fixture-execute");
        verify(service).retry(7L, plan, command, "fixture-retry");
        verify(service).pause(7L, plan, new NasCopyCleanupDtos.PauseRequest("a".repeat(64), 2L), "fixture-pause");
    }

    @Test void prepareUsesTheCurrentCompanyIdentityAndNeverCachesItsSafeReceipt() throws Exception {
        when(principals.requireCurrentPrincipal()).thenReturn(new AuthenticatedPrincipal(7L, "fixture", null));
        when(service.prepare(eq(7L), any(), eq("fixture-plan"))).thenReturn(
            new NasCopyCleanupApplicationService.PlanResult("ncp_00000000-0000-0000-0000-000000000001",
                "RELOAD_REQUIRED", null, List.of()));
        var mvc = MockMvcBuilders.standaloneSetup(new NasCopyCleanupController(principals, service)).build();
        mvc.perform(post(BASE + "/plans").header("Idempotency-Key", "fixture-plan")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"projectId":23,"storageObjectIds":[31],"cutoffAt":"2026-11-02T00:00:00Z","maxDeleteBytes":4}
                """))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.outcome").value("RELOAD_REQUIRED"));
        verify(service).prepare(7L, new NasCopyCleanupDtos.PlanRequest(23L, List.of(31L),
            Instant.parse("2026-11-02T00:00:00Z"), 4L), "fixture-plan");
    }
}
