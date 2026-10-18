package com.zhuoyu.delivery.mobile.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import com.zhuoyu.delivery.mobile.messaging.MobileNotificationPreferencePort.Preference;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.NotificationDeliveryState;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.NotificationPreferenceRequest;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import java.util.List;
import org.junit.jupiter.api.Test;

class MobileMessagingNotificationPreferenceTest {

    @Test
    void reportsNotBoundWithoutProviderSubjectAndUnavailableWithoutTemplate() {
        MobileMessagingAccessGuard guard = mock(MobileMessagingAccessGuard.class);
        MobileNotificationPreferencePort preferences =
            mock(MobileNotificationPreferencePort.class);
        when(guard.listReadableProjects(current())).thenReturn(List.of());
        when(preferences.find(42L)).thenReturn(new Preference(true, false));

        var service = service(guard, preferences, configuredProperties());
        assertThat(service.notificationPreference(current()).deliveryState())
            .isEqualTo(NotificationDeliveryState.NOT_BOUND);

        when(preferences.find(42L)).thenReturn(new Preference(true, false));
        CollaborationMessagingNotificationProperties missingTemplate =
            configuredProperties();
        missingTemplate.setTemplateId("");
        service = service(guard, preferences, missingTemplate);
        assertThat(service.notificationPreference(current()).deliveryState())
            .isEqualTo(NotificationDeliveryState.UNAVAILABLE);
    }

    @Test
    void persistsEnabledPreferenceAndOnlyReportsReadyWhenAllServerGatesExist() {
        MobileMessagingAccessGuard guard = mock(MobileMessagingAccessGuard.class);
        MobileNotificationPreferencePort preferences =
            mock(MobileNotificationPreferencePort.class);
        when(guard.listReadableProjects(current())).thenReturn(List.of());
        when(preferences.update(42L, true)).thenReturn(new Preference(true, true));

        var status = service(guard, preferences, configuredProperties())
            .updateNotificationPreference(
                current(),
                new NotificationPreferenceRequest(true)
            );

        assertThat(status.enabled()).isTrue();
        assertThat(status.deliveryState()).isEqualTo(NotificationDeliveryState.READY);
    }

    private static MobileMessagingService service(
        MobileMessagingAccessGuard guard,
        MobileNotificationPreferencePort preferences,
        CollaborationMessagingNotificationProperties properties
    ) {
        return new MobileMessagingService(
            guard,
            mock(com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService.class),
            mock(MobileMessagingCursorCodec.class),
            preferences,
            properties
        );
    }

    private static CollaborationMessagingNotificationProperties configuredProperties() {
        var properties = new CollaborationMessagingNotificationProperties();
        properties.setEnabled(true);
        properties.setWorkerEnabled(true);
        properties.setTemplateId("template-1");
        properties.setPagePath("pages/messages/conversation");
        properties.setSubjectEncryptionKey("candidate-only-secret");
        properties.setProjectField("thing1");
        properties.setSenderField("thing2");
        properties.setTypeField("phrase3");
        properties.setTimeField("time4");
        return properties;
    }

    private static CurrentMobileSession current() {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L, 9L),
            null
        );
    }
}
