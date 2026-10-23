package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectDiscovery;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectPreflight;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NasInitializationControllerTest {
    private NasRootAdmissionService admission;
    private NasInitializationApplicationService initialization;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var principals = mock(SecurityPrincipalAccessor.class);
        admission = mock(NasRootAdmissionService.class);
        initialization = mock(NasInitializationApplicationService.class);
        when(principals.requireCurrentPrincipal()).thenReturn(new AuthenticatedPrincipal(7L, "isolated.admin", null));
        mvc = MockMvcBuilders.standaloneSetup(new NasInitializationController(principals, admission, initialization))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void discoveryUsesTheAuthenticatedCompanyActorAndNeverAcceptsAClientRootPath() throws Exception {
        when(admission.discover(7L)).thenReturn(new NasProjectDiscovery("nsd_" + "a".repeat(36), Instant.EPOCH, 0, List.of()));
        mvc.perform(post("/api/data-steward/nas-initialization/discoveries"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projects").isArray());
        verify(admission).discover(7L);
    }

    @Test
    void authorizationFailureIsNotCacheableAndKeepsTheStableBusinessCode() throws Exception {
        when(admission.discover(7L)).thenThrow(new BusinessException("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN", "仅超级管理员可执行该操作", org.springframework.http.HttpStatus.FORBIDDEN));
        mvc.perform(post("/api/data-steward/nas-initialization/discoveries"))
            .andExpect(status().isForbidden())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN"));
    }

    @Test
    void preflightUsesOnlyTheOpaqueCandidateAndTheCurrentActor() throws Exception {
        String candidate = "nsc_" + java.util.UUID.randomUUID();
        when(admission.preflight(7L, candidate)).thenReturn(new NasProjectPreflight(candidate,
            "项目", "EXISTING_PROJECT", true, null, null, null));
        mvc.perform(post("/api/data-steward/nas-initialization/candidates/" + candidate + ":preflight"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.candidateHandle").value(candidate))
            .andExpect(jsonPath("$.data.disposition").value("EXISTING_PROJECT"))
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        verify(admission).preflight(7L, candidate);
    }

    @Test
    void progressIsScopedToBothOpaqueProjectAndRunWithoutAcceptingAnActorParameter() throws Exception {
        String project = "nsp_" + java.util.UUID.randomUUID();
        String run = "nsr_" + java.util.UUID.randomUUID();
        when(initialization.get(7L, project, run)).thenReturn(new com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun(
            project, run, 1, 2, "INITIALIZE", com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.QUEUED,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.DISCOVER,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress.empty(), Instant.EPOCH, true, false));
        mvc.perform(get("/api/data-steward/nas-initialization/projects/" + project + "/runs/" + run).param("actor", "999"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.runHandle").value(run))
            .andExpect(jsonPath("$.data.progress.observed").value(0))
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        verify(initialization).get(7L, project, run);
    }

    @Test
    void cancellationRequiresTheExpectedRunRowVersion() throws Exception {
        String project = "nsp_" + java.util.UUID.randomUUID();
        String run = "nsr_" + java.util.UUID.randomUUID();
        when(initialization.cancel(7L, project, run, 9)).thenReturn(new com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun(
            project, run, 1, 10, "INITIALIZE", com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.CANCELLED,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.INVENTORY,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress.empty(), Instant.EPOCH, false, true));
        mvc.perform(post("/api/data-steward/nas-initialization/projects/" + project + "/runs/" + run + ":cancel")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"expectedRowVersion\":9}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("CANCELLED"))
            .andExpect(jsonPath("$.data.rowVersion").value(10));
        verify(initialization).cancel(7L, project, run, 9);
    }

    @Test
    void invalidCancellationBodiesFailBeforeAnyApplicationCommandAndAreNotCached() throws Exception {
        String path = "/api/data-steward/nas-initialization/projects/nsp_" + java.util.UUID.randomUUID()
            + "/runs/nsr_" + java.util.UUID.randomUUID() + ":cancel";
        for (String body : List.of("{}", "{\"expectedRowVersion\":-1}", "{\"expectedRowVersion\":\"not-a-number\"}")) {
            mvc.perform(post(path).contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value("NAS_INITIALIZATION_REQUEST_INVALID"));
        }
        org.mockito.Mockito.verifyNoInteractions(initialization);
    }
}
