package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2AutoDiscoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2AutoDiscoveryRepository.DiscoveryCandidate;
import org.junit.jupiter.api.Test;

class BimLwV2AutoDiscoveryServiceTest {

    private final BimLwV2AutoDiscoveryProperties properties =
        new BimLwV2AutoDiscoveryProperties();
    private final BimLwV2AutomationPolicyService policies = mock(
        BimLwV2AutomationPolicyService.class
    );
    private final BimLwV2AutoDiscoveryRepository discovery = mock(
        BimLwV2AutoDiscoveryRepository.class
    );
    private final BimLwV2FileSubmissionService submissions = mock(
        BimLwV2FileSubmissionService.class
    );
    private final BimLwV2LegacyIfcContentProbe contentProbe = mock(
        BimLwV2LegacyIfcContentProbe.class
    );
    private final BimLwV2AutoDiscoveryService service =
        new BimLwV2AutoDiscoveryService(
            properties, policies, discovery, submissions, contentProbe
        );

    @Test
    void disabledDiscoveryDoesNotReadOrWriteAnyLedger() {
        assertThat(service.discover(505L, 18_497L)).isFalse();

        verify(policies, never()).autoSubmissionAllowed(505L);
        verify(discovery, never()).candidate(505L, 18_497L);
        verify(contentProbe, never()).requireIfc(anyString(), org.mockito.ArgumentMatchers.any());
        verify(submissions, never()).submitAutomaticExact(eq(7L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void disabledReconciliationDoesNotEvenReadEnabledProjects() {
        assertThat(service.reconcileAll()).isZero();

        verify(discovery, never()).enabledProjects();
        verify(contentProbe, never()).requireIfc(anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void eligibleExactSourceUsesOneIdempotentEventAndAutomaticSubmissionPath() {
        enable();
        DiscoveryCandidate candidate = candidate();
        when(policies.autoSubmissionAllowed(505L)).thenReturn(true);
        when(discovery.activeServiceUser(7L)).thenReturn(true);
        when(discovery.candidate(505L, 18_497L)).thenReturn(candidate);
        when(discovery.begin(anyString(), org.mockito.ArgumentMatchers.eq(candidate)))
            .thenReturn(true);
        when(discovery.eventId(anyString())).thenReturn(81L);
        when(submissions.submitAutomaticExact(eq(7L), org.mockito.ArgumentMatchers.any())).thenReturn(
            new BimLwV2FileSubmissionService.SubmissionResult(
                31L, 505L, 74L, 18_497L, 73_341L, 11_458L,
                "IFC", "V1", "PENDING"
            )
        );

        assertThat(service.discover(505L, 18_497L)).isTrue();

        var key = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(discovery).begin(key.capture(), org.mockito.ArgumentMatchers.eq(candidate));
        assertThat(key.getValue()).matches("[0-9a-f]{64}");
        verify(contentProbe).requireIfc(
            key.getValue(), new BimLwV2LegacyIfcContentProbe.ProbeSource(
                81L, 505L, 18_497L, 73_341L, 61_964L, 11_458L,
                "a".repeat(64), 4096L
            )
        );
        verify(discovery).complete(key.getValue(), 31L);
        verify(submissions).submitAutomaticExact(
            7L,
            new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
                505L, 18_497L, 73_341L, 61_964L, 11_458L,
                "a".repeat(64), 4096L
            )
        );
    }

    @Test
    void canonicalIfcMimeSkipsContentProbeButKeepsExactSubmissionFence() {
        enable();
        DiscoveryCandidate candidate = canonicalCandidate();
        when(policies.autoSubmissionAllowed(505L)).thenReturn(true);
        when(discovery.activeServiceUser(7L)).thenReturn(true);
        when(discovery.candidate(505L, 18_497L)).thenReturn(candidate);
        when(discovery.begin(anyString(), eq(candidate))).thenReturn(true);
        when(submissions.submitAutomaticExact(eq(7L), org.mockito.ArgumentMatchers.any()))
            .thenReturn(new BimLwV2FileSubmissionService.SubmissionResult(
                31L, 505L, 74L, 18_497L, 73_341L, 11_458L,
                "IFC", "V1", "PENDING"
            ));

        assertThat(service.discover(505L, 18_497L)).isTrue();

        verify(contentProbe, never()).requireIfc(anyString(), org.mockito.ArgumentMatchers.any());
        verify(submissions).submitAutomaticExact(
            7L,
            new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
                505L, 18_497L, 73_341L, 61_964L, 11_458L,
                "a".repeat(64), 4096L
            )
        );
    }

    @Test
    void invalidLegacyIfcContentFailsTheEventWithoutCreatingAJob() {
        enable();
        DiscoveryCandidate candidate = candidate();
        when(policies.autoSubmissionAllowed(505L)).thenReturn(true);
        when(discovery.activeServiceUser(7L)).thenReturn(true);
        when(discovery.candidate(505L, 18_497L)).thenReturn(candidate);
        when(discovery.begin(anyString(), eq(candidate))).thenReturn(true);
        when(discovery.eventId(anyString())).thenReturn(81L);
        org.mockito.Mockito.doThrow(new com.zhuoyu.delivery.shared.exception.BusinessException(
            "BIM_LW_SOURCE_CONTENT_MISMATCH",
            "IFC 文件内容校验失败",
            org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY
        )).when(contentProbe).requireIfc(anyString(), org.mockito.ArgumentMatchers.any());

        assertThat(service.discover(505L, 18_497L)).isFalse();

        verify(discovery).fail(anyString(), eq("BIM_LW_SOURCE_CONTENT_MISMATCH"));
        verify(submissions, never()).submitAutomaticExact(eq(7L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void existingDiscoveryEventDoesNotCreateAnotherJob() {
        enable();
        when(policies.autoSubmissionAllowed(505L)).thenReturn(true);
        when(discovery.activeServiceUser(7L)).thenReturn(true);
        when(discovery.candidate(505L, 18_497L)).thenReturn(candidate());
        when(discovery.begin(anyString(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(false);

        assertThat(service.discover(505L, 18_497L)).isFalse();
        verify(contentProbe, never()).requireIfc(anyString(), org.mockito.ArgumentMatchers.any());
        verify(submissions, never()).submitAutomaticExact(eq(7L), org.mockito.ArgumentMatchers.any());
    }

    private void enable() {
        properties.setDiscoveryEnabled(true);
        properties.setServiceUserId(7L);
    }

    private static DiscoveryCandidate candidate() {
        return new DiscoveryCandidate(
            505L, 18_497L, 73_341L, 61_964L, 11_458L,
            "a".repeat(64), 4096L, true
        );
    }

    private static DiscoveryCandidate canonicalCandidate() {
        return new DiscoveryCandidate(
            505L, 18_497L, 73_341L, 61_964L, 11_458L,
            "a".repeat(64), 4096L, false
        );
    }
}
