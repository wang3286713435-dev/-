package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyUpdateRequest;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwAutomationPolicyRepository;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwAutomationPolicyRepository.PolicySnapshot;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class BimLwV2AutomationPolicyServiceTest {

    private final BimLwAutomationPolicyRepository policies = mock(
        BimLwAutomationPolicyRepository.class
    );
    private final BimLwV2SubmissionProperties safety = new BimLwV2SubmissionProperties();
    private final SystemRoleApplicationService roles = mock(
        SystemRoleApplicationService.class
    );
    private final BimLwV2AutomationPolicyService service =
        new BimLwV2AutomationPolicyService(policies, safety, roles);

    @Test
    void effectiveAutomationRemainsOffUntilSubmissionAndBothPoliciesAreOn() {
        when(policies.read(505L)).thenReturn(snapshot(true, true));

        assertThat(service.read(505L, true).effectiveEnabled()).isFalse();
        assertThat(service.autoSubmissionAllowed(505L)).isFalse();

        safety.setEnabled(true);
        assertThat(service.read(505L, true).effectiveEnabled()).isTrue();
        when(policies.autoClaimAllowed(505L)).thenReturn(true);
        assertThat(service.autoSubmissionAllowed(505L)).isTrue();
    }

    @Test
    void globalMutationRequiresSuperAdminAndUsesAnOpaqueIdempotencyDigest() {
        safety.setEnabled(true);
        when(policies.updateGlobal(any())).thenReturn(snapshot(true, false));

        var result = service.updateGlobal(
            7L,
            new AutomationPolicyUpdateRequest(true, 3L, "controlled rollout"),
            "request-key"
        );

        verify(roles).requireSuperAdmin(7L);
        var command = org.mockito.ArgumentCaptor.forClass(
            BimLwAutomationPolicyRepository.UpdateCommand.class
        );
        verify(policies).updateGlobal(command.capture());
        assertThat(command.getValue().idempotencyKey()).matches("[0-9a-f]{64}");
        assertThat(command.getValue().idempotencyKey()).doesNotContain("request-key");
        assertThat(result.globalEnabled()).isTrue();
    }

    private static PolicySnapshot snapshot(boolean global, boolean project) {
        Instant now = Instant.parse("2026-08-27T00:00:00Z");
        return new PolicySnapshot(global, project, 3L, 4L, now, now);
    }
}
