package com.zhuoyu.delivery.collaboration.business;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfilePublicResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectMembersSummaryResponse;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileApplicationService;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileVersionConflictException;
import com.zhuoyu.delivery.shared.contract.collaboration.CollaborationBimDtos.UpdateProjectBusinessProfileRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AuthoritativeBusinessProfileGatewayTest {

    private ProjectBusinessProfileApplicationService authoritativeService;
    private AuthoritativeBusinessProfileGateway gateway;

    @BeforeEach
    void setUp() {
        authoritativeService = mock(ProjectBusinessProfileApplicationService.class);
        gateway = new AuthoritativeBusinessProfileGateway(authoritativeService);
    }

    @Test
    void getMapsOnlyTheFrozenCollaborationOwnerFields() {
        when(authoritativeService.getBusinessProfile(7L, 503L)).thenReturn(profile(8L, "400000.00"));

        BusinessProfileGateway.Profile result = gateway.getProfile(7L, 503L);

        assertThat(result.resourceProjectId()).isEqualTo(503L);
        assertThat(result.budgetAmount()).isEqualByComparingTo("1200000.00");
        assertThat(result.contractAmount()).isEqualByComparingTo("1000000.00");
        assertThat(result.receivedAmount()).isEqualByComparingTo("400000.00");
        assertThat(result.rowVersion()).isEqualTo(8L);
    }

    @Test
    void authoritativePublicViewFailsForbiddenInsteadOfLeakingAPartialShape() {
        when(authoritativeService.getBusinessProfile(7L, 503L)).thenReturn(
            new ProjectBusinessProfilePublicResponse(
                503L,
                "P-503",
                "C 塔项目",
                new ProjectMembersSummaryResponse(10, 1, 8, 1)
            )
        );

        assertThatThrownBy(() -> gateway.getProfile(7L, 503L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_PROJECT_OWNER_REQUIRED");
    }

    @Test
    void updatePreservesAuthoritativeFieldsThatAreNotExposedByCollaboration() {
        ProjectBusinessProfileResponse before = profile(8L, "400000.00");
        ProjectBusinessProfileResponse after = profile(9L, "500000.00");
        when(authoritativeService.getBusinessProfile(7L, 503L)).thenReturn(before);
        when(authoritativeService.updateBusinessProfile(eq(7L), eq(503L), org.mockito.ArgumentMatchers.any()))
            .thenReturn(after);
        UpdateProjectBusinessProfileRequest request = request(8L, "500000.00");

        BusinessProfileGateway.Profile result = gateway.updateProfile(7L, 503L, request);

        ArgumentCaptor<ProjectBusinessProfileUpdateRequest> captor =
            ArgumentCaptor.forClass(ProjectBusinessProfileUpdateRequest.class);
        verify(authoritativeService).updateBusinessProfile(eq(7L), eq(503L), captor.capture());
        ProjectBusinessProfileUpdateRequest delegated = captor.getValue();
        assertThat(delegated.expectedVersion()).isEqualTo(8L);
        assertThat(delegated.receivedAmount()).isEqualByComparingTo("500000.00");
        assertThat(delegated.sourcePaymentProgressPercent()).isEqualByComparingTo("39.50");
        assertThat(delegated.plannedStartDate()).isEqualTo(LocalDate.parse("2026-01-15"));
        assertThat(delegated.actualDeliveryDate()).isEqualTo(LocalDate.parse("2026-12-20"));
        assertThat(delegated.currencyCode()).isEqualTo("CNY");
        assertThat(delegated.stagePaymentSummaryJson()).isEqualTo("{\"phase\":1}");
        assertThat(delegated.feishuRecordId()).isEqualTo("rec-503");
        assertThat(result.rowVersion()).isEqualTo(9L);
    }

    @Test
    void versionConflictIsTranslatedWithTheLatestAuthoritativeProfile() {
        ProjectBusinessProfileResponse before = profile(8L, "400000.00");
        ProjectBusinessProfileResponse latest = profile(10L, "600000.00");
        when(authoritativeService.getBusinessProfile(7L, 503L)).thenReturn(before);
        when(authoritativeService.updateBusinessProfile(eq(7L), eq(503L), org.mockito.ArgumentMatchers.any()))
            .thenThrow(new ProjectBusinessProfileVersionConflictException(latest));

        assertThatThrownBy(() -> gateway.updateProfile(7L, 503L, request(8L, "500000.00")))
            .isInstanceOf(BusinessProfileGateway.VersionConflict.class)
            .satisfies(error -> {
                BusinessProfileGateway.VersionConflict conflict =
                    (BusinessProfileGateway.VersionConflict) error;
                assertThat(conflict.latestProfile().resourceProjectId()).isEqualTo(503L);
                assertThat(conflict.latestProfile().receivedAmount()).isEqualByComparingTo("600000.00");
                assertThat(conflict.latestProfile().rowVersion()).isEqualTo(10L);
            });
    }

    private static UpdateProjectBusinessProfileRequest request(long version, String receivedAmount) {
        return new UpdateProjectBusinessProfileRequest(
            version,
            new BigDecimal("1200000.00"),
            new BigDecimal("1000000.00"),
            new BigDecimal(receivedAmount),
            "PARTIAL",
            LocalDate.parse("2026-08-31"),
            "建设单位",
            new BigDecimal("70.00"),
            LocalDate.parse("2026-12-31"),
            "更新回款"
        );
    }

    private static ProjectBusinessProfileResponse profile(long version, String receivedAmount) {
        return new ProjectBusinessProfileResponse(
            503L,
            "P-503",
            "C 塔项目",
            new BigDecimal("1200000.00"),
            new BigDecimal("1000000.00"),
            new BigDecimal(receivedAmount),
            new BigDecimal("40.00"),
            "建设单位",
            new BigDecimal("65.00"),
            new BigDecimal("39.50"),
            "PARTIAL",
            LocalDate.parse("2026-08-31"),
            LocalDate.parse("2026-01-15"),
            LocalDate.parse("2026-12-31"),
            LocalDate.parse("2026-12-20"),
            "CNY",
            "按计划推进",
            "{\"phase\":1}",
            "rec-503",
            LocalDateTime.parse("2026-07-21T12:00:00"),
            "FEISHU",
            "FEISHU_TO_PLATFORM",
            LocalDateTime.parse("2026-07-21T12:01:00"),
            new ProjectMembersSummaryResponse(10, 1, 8, 1),
            true,
            true,
            version
        );
    }
}
