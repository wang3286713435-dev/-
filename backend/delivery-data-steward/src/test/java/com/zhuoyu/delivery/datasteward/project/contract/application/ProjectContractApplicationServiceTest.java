package com.zhuoyu.delivery.datasteward.project.contract.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProfileRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProfileWrite;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProjectRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.StageRow;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.StageWrite;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractStageRequest;
import com.zhuoyu.delivery.datasteward.project.contract.dto.ProjectContractDtos.ProjectContractUpdateRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProjectContractApplicationServiceTest {

    private ProjectContractRepository repository;
    private AuthorizationGateway authorization;
    private AuditLogApplicationService auditLogs;
    private ProjectContractApplicationService service;

    @BeforeEach
    void setUp() {
        repository = mock(ProjectContractRepository.class);
        authorization = mock(AuthorizationGateway.class);
        auditLogs = mock(AuditLogApplicationService.class);
        service = new ProjectContractApplicationService(
            repository,
            authorization,
            auditLogs,
            new ProjectContractCalculator(),
            new ObjectMapper().findAndRegisterModules(),
            Clock.fixed(Instant.parse("2026-08-05T00:00:00Z"), ZoneOffset.UTC)
        );
    }

    @Test
    void firstReadReturnsSixDefaultStagesWithoutWritingRows() {
        ProjectRow project = new ProjectRow(503L, "P-503", "启航华居项目", "ACTIVE");
        when(repository.findProject(503L, false)).thenReturn(Optional.of(project));
        when(repository.findProfile(503L, false)).thenReturn(Optional.empty());
        when(repository.findStages(503L, false)).thenReturn(List.of());
        when(authorization.isAllowed(7L, 503L, "PROJECT_CONTRACT:MANAGE", "PROJECT"))
            .thenReturn(true);

        var response = service.getContract(7L, 503L);

        assertThat(response.projectName()).isEqualTo("启航华居项目");
        assertThat(response.contractVersion()).isEqualTo("PROJECT_CONTRACT_QUERY_V1");
        assertThat(response.stages()).extracting("stageName").containsExactly(
            "合同签订款", "项目启动款", "方案成果款", "阶段成果款", "交付验收款", "尾款"
        );
        assertThat(response.stages()).extracting("plannedPercent").containsOnlyNulls();
        assertThat(response.editable()).isTrue();
        verify(repository, times(2)).findProject(503L, false);
        verify(repository).findProfile(503L, false);
        verify(repository).findStages(503L, false);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void savesSixStagesAndWritesOnlyTheDerivedFinancialSummary() {
        ProjectRow beforeProject = new ProjectRow(503L, "P-503", "旧项目名", "ACTIVE");
        ProjectRow afterProject = new ProjectRow(503L, "P-503", "启航华居项目", "ACTIVE");
        when(repository.findProject(503L, true)).thenReturn(Optional.of(beforeProject));
        when(repository.findProject(503L, false)).thenReturn(Optional.of(afterProject));
        when(repository.findProfile(503L, true)).thenReturn(Optional.empty());
        when(repository.findStages(503L, true)).thenReturn(List.of());
        when(repository.updateProjectName(503L, "启航华居项目", 7L)).thenReturn(1);
        when(repository.createProfile(any(ProfileWrite.class))).thenReturn(1);
        when(repository.createStage(any(StageWrite.class))).thenReturn(1);
        when(repository.findProfile(503L, false)).thenReturn(Optional.of(profile("400000.00", 1L)));
        when(repository.findStages(503L, false)).thenReturn(savedStages());
        when(authorization.isAllowed(7L, 503L, "PROJECT_CONTRACT:MANAGE", "PROJECT"))
            .thenReturn(true);

        var response = service.updateContract(7L, 503L, updateRequest("400000.00", 0L));

        assertThat(response.projectName()).isEqualTo("启航华居项目");
        assertThat(response.receivedAmount()).isEqualByComparingTo("400000.00");
        assertThat(response.outstandingAmount()).isEqualByComparingTo("600000.00");
        assertThat(response.nextIncompleteStageNo()).isEqualTo(3);
        ArgumentCaptor<ProfileWrite> profileWrite = ArgumentCaptor.forClass(ProfileWrite.class);
        verify(repository).createProfile(profileWrite.capture());
        assertThat(profileWrite.getValue().receivedAmount()).isEqualByComparingTo("400000.00");
        assertThat(profileWrite.getValue().paymentProgressPercent()).isEqualByComparingTo("40.00");
        verify(auditLogs).record(
            eq(503L), eq("data-steward"), eq("project.contract.update"),
            eq("PROJECT_CONTRACT"), eq("503"), eq(7L), any()
        );
    }

    @Test
    void firstStageSaveCannotSilentlyChangeALegacyReceivedAmount() {
        ProjectRow project = new ProjectRow(503L, "P-503", "启航华居项目", "ACTIVE");
        when(repository.findProject(503L, true)).thenReturn(Optional.of(project));
        when(repository.findProfile(503L, true)).thenReturn(Optional.of(profile("400000.00", 8L)));
        when(repository.findStages(503L, true)).thenReturn(List.of());

        assertThatThrownBy(() -> service.updateContract(7L, 503L, updateRequest("200000.00", 8L)))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_LEGACY_SUMMARY_MISMATCH");
    }

    @Test
    void staleExpectedVersionReturnsTheLatestContractWithoutWriting() {
        ProjectRow project = new ProjectRow(503L, "P-503", "启航华居项目", "ACTIVE");
        ProfileRow current = profile("400000.00", 9L);
        when(repository.findProject(503L, true)).thenReturn(Optional.of(project));
        when(repository.findProfile(503L, true)).thenReturn(Optional.of(current));
        when(repository.findStages(503L, true)).thenReturn(savedStages());
        when(repository.findProject(503L, false)).thenReturn(Optional.of(project));
        when(repository.findProfile(503L, false)).thenReturn(Optional.of(current));
        when(repository.findStages(503L, false)).thenReturn(savedStages());

        assertThatThrownBy(() -> service.updateContract(7L, 503L, updateRequest("400000.00", 8L)))
            .isInstanceOf(ProjectContractVersionConflictException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_VERSION_CONFLICT");
    }

    private static ProjectContractUpdateRequest updateRequest(String receivedAmount, long version) {
        BigDecimal receivedTotal = new BigDecimal(receivedAmount);
        BigDecimal receivedPercent = receivedTotal
            .multiply(new BigDecimal("100"))
            .divide(new BigDecimal("1000000.00"));
        return new ProjectContractUpdateRequest(
            version,
            "启航华居项目",
            "甲方单位",
            new BigDecimal("1000000.00"),
            LocalDate.of(2026, 8, 20),
            3,
            "仅用于测试的备注",
            List.of(
                stageRequest(1, "合同签订款", "20.00", receivedPercent.min(new BigDecimal("20.00"))),
                stageRequest(2, "项目启动款", "20.00", receivedPercent.subtract(new BigDecimal("20.00")).max(BigDecimal.ZERO)),
                stageRequest(3, "方案成果款", "20.00", BigDecimal.ZERO),
                stageRequest(4, "阶段成果款", "20.00", BigDecimal.ZERO),
                stageRequest(5, "交付验收款", "15.00", BigDecimal.ZERO),
                stageRequest(6, "尾款", "5.00", BigDecimal.ZERO)
            )
        );
    }

    private static ProjectContractStageRequest stageRequest(
        int stageNo,
        String name,
        String planned,
        BigDecimal received
    ) {
        return new ProjectContractStageRequest(
            stageNo,
            name,
            new BigDecimal(planned),
            received.setScale(2)
        );
    }

    private static ProfileRow profile(String receivedAmount, long rowVersion) {
        return new ProfileRow(
            503L,
            "甲方单位",
            new BigDecimal("1000000.00"),
            new BigDecimal(receivedAmount),
            new BigDecimal(receivedAmount).movePointLeft(4),
            "PARTIAL",
            LocalDate.of(2026, 8, 20),
            3,
            "既有备注",
            null,
            rowVersion
        );
    }

    private static List<StageRow> savedStages() {
        return List.of(
            stageRow(1, "合同签订款", "20.00", "20.00"),
            stageRow(2, "项目启动款", "20.00", "20.00"),
            stageRow(3, "方案成果款", "20.00", "0.00"),
            stageRow(4, "阶段成果款", "20.00", "0.00"),
            stageRow(5, "交付验收款", "15.00", "0.00"),
            stageRow(6, "尾款", "5.00", "0.00")
        );
    }

    private static StageRow stageRow(int no, String name, String planned, String received) {
        return new StageRow(
            (long) no,
            503L,
            no,
            name,
            new BigDecimal(planned),
            new BigDecimal(received),
            1L
        );
    }
}
