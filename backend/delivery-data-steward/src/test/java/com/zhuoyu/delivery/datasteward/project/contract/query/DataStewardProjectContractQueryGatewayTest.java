package com.zhuoyu.delivery.datasteward.project.contract.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.project.contract.application.ProjectContractCalculator;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProjectRow;
import com.zhuoyu.delivery.shared.contract.project.ProjectContractQueryDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DataStewardProjectContractQueryGatewayTest {

    @Test
    void returnsTheCanonicalReadModelWithoutWritingOrInventingStagePercentages() {
        ProjectContractRepository repository = mock(ProjectContractRepository.class);
        when(repository.findProject(503L, false)).thenReturn(Optional.of(
            new ProjectRow(503L, "P-503", "启航华居项目", "ACTIVE")
        ));
        when(repository.findProfile(503L, false)).thenReturn(Optional.empty());
        when(repository.findStages(503L, false)).thenReturn(List.of());
        var gateway = new DataStewardProjectContractQueryGateway(
            repository,
            new ProjectContractCalculator(),
            Clock.fixed(Instant.parse("2026-08-06T00:00:00Z"), ZoneOffset.UTC)
        );

        var result = gateway.findByProjectId(503L, false);

        assertThat(result.contractVersion())
            .isEqualTo(ProjectContractQueryDtos.CONTRACT_VERSION);
        assertThat(result.stages()).hasSize(6);
        assertThat(result.stages()).extracting("plannedPercent").containsOnlyNulls();
        assertThat(result.editable()).isFalse();
        assertThat(result.availableActions())
            .containsExactly(ProjectContractQueryDtos.ProjectContractAction.VIEW);
        verify(repository).findProject(503L, false);
        verify(repository).findProfile(503L, false);
        verify(repository).findStages(503L, false);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void rejectsARepositoryRowThatDoesNotBelongToTheRequestedProject() {
        ProjectContractRepository repository = mock(ProjectContractRepository.class);
        when(repository.findProject(503L, false)).thenReturn(Optional.of(
            new ProjectRow(504L, "P-504", "其他项目", "ACTIVE")
        ));
        var gateway = new DataStewardProjectContractQueryGateway(
            repository,
            new ProjectContractCalculator(),
            Clock.fixed(Instant.parse("2026-08-06T00:00:00Z"), ZoneOffset.UTC)
        );

        assertThatThrownBy(() -> gateway.findByProjectId(503L, false))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("PROJECT_CONTRACT_NOT_FOUND");

        verify(repository).findProject(503L, false);
        verifyNoMoreInteractions(repository);
    }
}
