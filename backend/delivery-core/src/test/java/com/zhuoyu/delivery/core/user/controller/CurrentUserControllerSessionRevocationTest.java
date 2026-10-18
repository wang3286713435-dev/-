package com.zhuoyu.delivery.core.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.application.AuthApplicationService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.application.CurrentUserApplicationService;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PostMapping;

class CurrentUserControllerSessionRevocationTest {

    @Test
    void frozenRevokeAllRouteUsesTheAuthenticatedEmployee() throws Exception {
        SecurityPrincipalAccessor principals = mock(SecurityPrincipalAccessor.class);
        CurrentUserApplicationService currentUsers =
            mock(CurrentUserApplicationService.class);
        when(principals.requireCurrentPrincipal()).thenReturn(new AuthenticatedPrincipal(
            9L,
            "employee",
            503L,
            7L,
            "sid-current"
        ));
        CurrentUserController controller = new CurrentUserController(
            principals,
            currentUsers,
            mock(ProjectAccessApplicationService.class),
            mock(AuthApplicationService.class)
        );

        controller.revokeAllSessions();

        verify(currentUsers).revokeAllSessions(9L, 503L);
        Method endpoint = CurrentUserController.class.getMethod("revokeAllSessions");
        assertThat(endpoint.getAnnotation(PostMapping.class).value())
            .containsExactly("/me/sessions:revoke-all");
    }
}
