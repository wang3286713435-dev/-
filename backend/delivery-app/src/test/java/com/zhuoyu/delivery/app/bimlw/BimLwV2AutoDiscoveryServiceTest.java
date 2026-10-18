package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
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
    private final BimLwV2AutoDiscoveryService service =
        new BimLwV2AutoDiscoveryService(
            properties, policies, discovery, submissions
        );

    @Test
    void disabledDiscoveryDoesNotReadOrWriteAnyLedger() {
        assertThat(service.discover(505L, 18_497L)).isFalse();

        verify(policies, never()).autoSubmissionAllowed(505L);
        verify(discovery, never()).candidate(505L, 18_497L);
        verify(submissions, never()).submitAutomatic(7L, 505L, 18_497L);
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
        when(submissions.submitAutomatic(7L, 505L, 18_497L)).thenReturn(
            new BimLwV2FileSubmissionService.SubmissionResult(
                31L, 505L, 74L, 18_497L, 73_341L, 11_458L,
                "IFC", "V1", "PENDING"
            )
        );

        assertThat(service.discover(505L, 18_497L)).isTrue();

        var key = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(discovery).begin(key.capture(), org.mockito.ArgumentMatchers.eq(candidate));
        assertThat(key.getValue()).matches("[0-9a-f]{64}");
        verify(discovery).complete(key.getValue(), 31L);
        verify(submissions).submitAutomatic(7L, 505L, 18_497L);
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
        verify(submissions, never()).submitAutomatic(7L, 505L, 18_497L);
    }

    private void enable() {
        properties.setDiscoveryEnabled(true);
        properties.setServiceUserId(7L);
    }

    private static DiscoveryCandidate candidate() {
        return new DiscoveryCandidate(505L, 18_497L, 73_341L, 61_964L, 11_458L);
    }
}
