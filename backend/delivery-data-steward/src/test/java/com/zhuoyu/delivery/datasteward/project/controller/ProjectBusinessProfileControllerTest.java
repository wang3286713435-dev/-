package com.zhuoyu.delivery.datasteward.project.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectMembersSummaryResponse;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileApplicationService;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileVersionConflictException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProjectBusinessProfileControllerTest {

    private ProjectBusinessProfileApplicationService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
        service = mock(ProjectBusinessProfileApplicationService.class);
        when(principals.requireCurrentPrincipal()).thenReturn(
            new AuthenticatedPrincipal(7L, "owner", 503L)
        );
        mockMvc = MockMvcBuilders.standaloneSetup(
                new ProjectBusinessProfileController(principals, service)
            )
            .setMessageConverters(new MappingJackson2HttpMessageConverter(
                Jackson2ObjectMapperBuilder.json()
                    .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                    .build()
            ))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @Test
    void versionConflictReturns409WithLatestBusinessProfile() throws Exception {
        ProjectBusinessProfileResponse latest = profile(9L, "500000.00");
        when(service.updateBusinessProfile(any(), any(), any()))
            .thenThrow(new ProjectBusinessProfileVersionConflictException(latest));

        mockMvc.perform(put("/api/data-steward/projects/503/business-profile")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "expectedVersion": 8,
                      "budgetAmount": 1200000.00,
                      "contractAmount": 1000000.00,
                      "receivedAmount": 450000.00,
                      "paymentStatus": "PARTIAL",
                      "currencyCode": "CNY"
                    }
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("COLLAB_BUSINESS_VERSION_CONFLICT"))
            .andExpect(jsonPath("$.data.rowVersion").value(9))
            .andExpect(jsonPath("$.data.receivedAmount").value(500000.00));

        verify(service).updateBusinessProfile(any(), any(), any(ProjectBusinessProfileUpdateRequest.class));
    }

    private ProjectBusinessProfileResponse profile(long rowVersion, String receivedAmount) {
        return new ProjectBusinessProfileResponse(
            503L,
            "P-503",
            "协同项目",
            new BigDecimal("1200000.00"),
            new BigDecimal("1000000.00"),
            new BigDecimal(receivedAmount),
            new BigDecimal("50.00"),
            "建设单位",
            new BigDecimal("65.00"),
            new BigDecimal("50.00"),
            "PARTIAL",
            null,
            null,
            null,
            null,
            "CNY",
            "最新经营数据",
            null,
            null,
            null,
            "PLATFORM",
            "MANUAL",
            null,
            new ProjectMembersSummaryResponse(4, 1, 2, 1),
            true,
            true,
            rowVersion
        );
    }
}
