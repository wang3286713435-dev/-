package com.zhuoyu.delivery.integration.collaboration;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

import com.zhuoyu.delivery.app.bimlw.*;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ModelPreviewAction;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CollaborationTemporaryPreviewAdapterTest {
    @Test
    void temporaryPriorityDelegatesToTheScopedApplicationPolicyWithoutGrantingLegacyPermission() {
        var service = mock(BimLwV2FilePreviewApplicationService.class);
        var authorization = mock(AuthorizationGateway.class);
        var policy = mock(BimLwV2TemporaryPreviewPolicy.class);
        when(policy.isTemporaryProject(900L)).thenReturn(true);
        var adapter = new CollaborationFileModelPreviewGatewayAdapter(service,
            mock(BimLwV2ProjectDashboardApplicationService.class), mock(BimLwV2AutomationPolicyService.class), authorization);
        adapter.setTemporaryPreview(policy);
        var actions = Set.of(ModelPreviewAction.VIEW_MODEL, ModelPreviewAction.SUBMIT_LIGHTWEIGHT);

        adapter.prioritize(700L, 900L, "lfh_fixture", actions, "fixture-key", null);

        verifyNoInteractions(authorization);
        verify(service).prioritize(700L, 900L, "lfh_fixture", actions, "fixture-key", null);
    }
}
