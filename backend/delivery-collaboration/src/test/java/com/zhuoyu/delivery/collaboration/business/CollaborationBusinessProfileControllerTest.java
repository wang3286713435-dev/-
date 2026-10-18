package com.zhuoyu.delivery.collaboration.business;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.membership.application.ProjectOwnerActionGuard;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.ProjectBusinessProfile;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.UpdateProjectBusinessProfileRequest;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationBusinessProfileControllerTest {

    private CollaborationBusinessProfileService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(CollaborationBusinessProfileService.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setBusinessWritesEnabled(true);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new CollaborationBusinessProfileController(service, properties)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void gateARejectsBusinessWritesBeforeCallingTheService() throws Exception {
        CollaborationProperties properties = new CollaborationProperties();
        properties.setBusinessWritesEnabled(false);
        MockMvc gated = MockMvcBuilders.standaloneSetup(
                new CollaborationBusinessProfileController(service, properties)
            )
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        gated.perform(put("/api/collaboration/projects/503/business-profile")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":8}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"));

        verifyNoInteractions(service);
    }

    @Test
    void frozenGetRouteUsesWorkspaceHeaderAndReturnsNoStoreOwnerProfile() throws Exception {
        when(service.getProfile(503L, "workspace-token")).thenReturn(profile(8L, "400000.00"));

        mockMvc.perform(get("/api/collaboration/projects/503/business-profile")
                .header("X-Collaboration-Session", "workspace-token"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.budgetAmount").value("1200000.00"))
            .andExpect(jsonPath("$.data.contractAmount").value("1000000.00"))
            .andExpect(jsonPath("$.data.receivedAmount").value("400000.00"))
            .andExpect(jsonPath("$.data.outstandingAmount").value("600000.00"))
            .andExpect(jsonPath("$.data.paymentProgressPercent").value(40.00))
            .andExpect(jsonPath("$.data.rowVersion").value(8));

        verify(service).getProfile(503L, "workspace-token");
    }

    @Test
    void frozenPutRouteAcceptsExpectedVersionWithoutARequestProjectId() throws Exception {
        when(service.updateProfile(
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("workspace-token"),
            org.mockito.ArgumentMatchers.any(UpdateProjectBusinessProfileRequest.class)
        )).thenReturn(profile(9L, "500000.00"));

        mockMvc.perform(put("/api/collaboration/projects/503/business-profile")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "expectedVersion": 8,
                      "budgetAmount": "1200000.00",
                      "contractAmount": "1000000.00",
                      "receivedAmount": "500000.00",
                      "paymentStatus": "PARTIAL",
                      "expectedPaymentDate": "2026-08-31",
                      "contractClientName": "建设单位",
                      "projectProgressPercent": 70,
                      "plannedDeliveryDate": "2026-12-31",
                      "businessRemark": "更新回款"
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.receivedAmount").value("500000.00"))
            .andExpect(jsonPath("$.data.rowVersion").value(9));
    }

    @Test
    void optimisticLockConflictReturns409WithLatestFrozenProfile() throws Exception {
        when(service.updateProfile(
            org.mockito.ArgumentMatchers.eq(503L),
            org.mockito.ArgumentMatchers.eq("workspace-token"),
            org.mockito.ArgumentMatchers.any(UpdateProjectBusinessProfileRequest.class)
        )).thenThrow(new CollaborationBusinessVersionConflictException(profile(10L, "600000.00")));

        mockMvc.perform(put("/api/collaboration/projects/503/business-profile")
                .header("X-Collaboration-Session", "workspace-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":8}"))
            .andExpect(status().isConflict())
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("COLLAB_BUSINESS_VERSION_CONFLICT"))
            .andExpect(jsonPath("$.data.projectId").value(503))
            .andExpect(jsonPath("$.data.receivedAmount").value("600000.00"))
            .andExpect(jsonPath("$.data.rowVersion").value(10));
    }

    @Test
    void facadeIsNotConditionallyHiddenByComponentScanOrder() {
        assertThat(CollaborationBusinessProfileService.class.getAnnotation(ConditionalOnBean.class)).isNull();
        assertThat(CollaborationBusinessProfileController.class.getAnnotation(ConditionalOnBean.class)).isNull();
    }

    @Test
    void gatewayActivatesFacade() {
        new ApplicationContextRunner()
            .withBean(WorkspaceAccessService.class, () -> mock(WorkspaceAccessService.class))
            .withBean(ProjectOwnerActionGuard.class, () -> mock(ProjectOwnerActionGuard.class))
            .withBean(BusinessProfileGateway.class, () -> mock(BusinessProfileGateway.class))
            .withUserConfiguration(
                CollaborationBusinessProfileService.class,
                CollaborationBusinessProfileController.class,
                CollaborationProperties.class
            )
            .run(context -> {
                assertThat(context.getStartupFailure()).isNull();
                assertThat(context.getBeansOfType(CollaborationBusinessProfileService.class)).hasSize(1);
                assertThat(context.getBeansOfType(CollaborationBusinessProfileController.class)).hasSize(1);
            });
    }

    private static ProjectBusinessProfile profile(long version, String receivedAmount) {
        BigDecimal received = new BigDecimal(receivedAmount);
        return new ProjectBusinessProfile(
            503L,
            new BigDecimal("1200000.00"),
            new BigDecimal("1000000.00"),
            received,
            new BigDecimal("1000000.00").subtract(received),
            received.multiply(new BigDecimal("0.0001")),
            "PARTIAL",
            LocalDate.parse("2026-08-31"),
            "建设单位",
            new BigDecimal("65.00"),
            LocalDate.parse("2026-12-31"),
            "按计划推进",
            version
        );
    }
}
