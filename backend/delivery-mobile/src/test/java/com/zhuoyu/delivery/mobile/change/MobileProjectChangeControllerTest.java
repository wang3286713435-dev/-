package com.zhuoyu.delivery.mobile.change;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeApplicationService;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeDtos.ProjectChangesDto;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class MobileProjectChangeControllerTest {

    @Test
    void delegatesOnlyAfterMobileGateAndMobilePrincipalChecks() {
        MobileFeatureGate features = mock(MobileFeatureGate.class);
        MobilePrincipalAccessor principals = mock(MobilePrincipalAccessor.class);
        ProjectChangeApplicationService changes =
            mock(ProjectChangeApplicationService.class);
        var principal = new AuthenticatedPrincipal(7L, "employee", 503L);
        when(principals.requireCurrent()).thenReturn(new CurrentMobileSession(
            principal,
            new MobileSessionIdentity(81L, "device-1")
        ));
        ProjectChangesDto expected = new ProjectChangesDto(
            List.of(),
            "cursor-next",
            Instant.parse("2026-07-24T05:00:00Z"),
            false,
            false
        );
        when(changes.poll(7L, 503L, "cursor-old", 20)).thenReturn(expected);
        var controller = new MobileProjectChangeController(
            features,
            principals,
            changes
        );

        var response = controller.poll(503L, "cursor-old", 20);

        verify(features).requireMobile();
        verify(principals).requireCurrent();
        verify(changes).poll(7L, 503L, "cursor-old", 20);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data()).isSameAs(expected);
    }
}
