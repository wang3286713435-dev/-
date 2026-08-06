package com.zhuoyu.delivery.datasteward.project.contract.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractApplicationService;
import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractVersionConflictException;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractUpdateRequest;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractAction;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractProfile;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos.ProjectContractStage;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProjectContractControllerTest {

    private ProjectContractApplicationService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
        service = mock(ProjectContractApplicationService.class);
        when(principals.requireCurrentPrincipal()).thenReturn(
            new AuthenticatedPrincipal(7L, "project.owner", 503L)
        );
        mockMvc = MockMvcBuilders.standaloneSetup(
                new ProjectContractController(principals, service)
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
    void getReturnsTheDerivedSummaryAndSixStageLedger() throws Exception {
        when(service.getContract(7L, 503L)).thenReturn(profile(8L));

        mockMvc.perform(get("/api/data-steward/projects/503/contract-profile"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", Matchers.containsString("private")))
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.projectName").value("启航华居项目"))
            .andExpect(jsonPath("$.data.receivedAmount").value(400000.00))
            .andExpect(jsonPath("$.data.outstandingAmount").value(600000.00))
            .andExpect(jsonPath("$.data.stages.length()").value(6))
            .andExpect(jsonPath("$.data.availableActions[1]").value("MANAGE"));
    }

    @Test
    void staleUpdateReturns409WithTheLatestReadOnlyContract() throws Exception {
        when(service.updateContract(any(), any(), any()))
            .thenThrow(new ProjectContractVersionConflictException(profile(9L)));

        mockMvc.perform(put("/api/data-steward/projects/503/contract-profile")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "expectedVersion": 8,
                      "projectName": "启航华居项目",
                      "contractClientName": "甲方单位",
                      "contractAmount": 1000000.00,
                      "expectedPaymentDate": "2026-08-20",
                      "paymentReminderLeadDays": 3,
                      "stages": []
                    }
                    """))
            .andExpect(status().isConflict())
            .andExpect(header().string("Cache-Control", Matchers.containsString("private")))
            .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.code").value("PROJECT_CONTRACT_VERSION_CONFLICT"))
            .andExpect(jsonPath("$.data.rowVersion").value(9));

        verify(service).updateContract(any(), any(), any(ProjectContractUpdateRequest.class));
    }

    private static ProjectContractProfile profile(long rowVersion) {
        return new ProjectContractProfile(
            ProjectContractQueryDtos.CONTRACT_VERSION,
            503L,
            "P-503",
            "启航华居项目",
            "甲方单位",
            new BigDecimal("1000000.00"),
            new BigDecimal("400000.00"),
            new BigDecimal("600000.00"),
            new BigDecimal("40.00"),
            "PARTIAL",
            LocalDate.of(2026, 8, 20),
            3,
            "按计划推进",
            List.of(
                stage(1, "合同签订款", "20.00", "20.00"),
                stage(2, "项目启动款", "20.00", "20.00"),
                stage(3, "方案成果款", "20.00", "0.00"),
                stage(4, "阶段成果款", "20.00", "0.00"),
                stage(5, "交付验收款", "15.00", "0.00"),
                stage(6, "尾款", "5.00", "0.00")
            ),
            3,
            "方案成果款",
            null,
            true,
            List.of(ProjectContractAction.VIEW, ProjectContractAction.MANAGE),
            rowVersion
        );
    }

    private static ProjectContractStage stage(
        int number,
        String name,
        String planned,
        String received
    ) {
        BigDecimal plannedPercent = new BigDecimal(planned);
        BigDecimal receivedPercent = new BigDecimal(received);
        BigDecimal plannedAmount = plannedPercent.movePointRight(4);
        BigDecimal receivedAmount = receivedPercent.movePointRight(4);
        return new ProjectContractStage(
            number,
            name,
            plannedPercent,
            receivedPercent,
            plannedAmount,
            receivedAmount,
            plannedAmount.subtract(receivedAmount),
            1L
        );
    }
}
