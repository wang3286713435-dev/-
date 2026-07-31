package com.zhuoyu.delivery.collaboration.messaging;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectCipher;
import com.zhuoyu.delivery.collaboration.identity.provider.WeChatMiniProgramClient;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.ClaimedNotification;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.DeliverySnapshot;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class MessageNotificationDeliveryServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-31T03:30:00Z");

    @Test
    void sendsOnlyAfterCurrentPermissionAndIdentityRecheck() {
        Fixture fixture = fixture();
        when(fixture.repository.findDelivery(11L, "worker-a"))
            .thenReturn(Optional.of(snapshot(fixture.cipher)));
        when(fixture.client.sendSubscriptionMessage(
            org.mockito.ArgumentMatchers.any(WeChatMiniProgramClient.SubscriptionMessage.class)
        )).thenReturn(new WeChatMiniProgramClient.SubscriptionDeliveryResult(true, 0));

        fixture.service.deliver(new ClaimedNotification(11L, "ntf_opaque", 1, "worker-a"));

        verify(fixture.authorization).requireAllowed(
            42L,
            503L,
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );
        verify(fixture.repository).markSent(11L, "worker-a", NOW);
    }

    @Test
    void cancelsClaimWhenProjectPermissionWasRevoked() {
        Fixture fixture = fixture();
        when(fixture.repository.findDelivery(11L, "worker-a"))
            .thenReturn(Optional.of(snapshot(fixture.cipher)));
        org.mockito.Mockito.doThrow(new BusinessException(
            "CORE_PROJECT_PERMISSION_FORBIDDEN",
            "forbidden",
            HttpStatus.FORBIDDEN
        )).when(fixture.authorization).requireAllowed(
            42L,
            503L,
            "CHAT:VIEW:PROJECT",
            "PROJECT"
        );

        fixture.service.deliver(new ClaimedNotification(11L, "ntf_opaque", 1, "worker-a"));

        verify(fixture.repository).markCancelled(
            11L,
            "worker-a",
            "PROJECT_ACCESS_REVOKED",
            NOW
        );
        verify(fixture.client, never()).sendSubscriptionMessage(
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void providerBusinessRejectionIsNotRetried() {
        Fixture fixture = fixture();
        when(fixture.repository.findDelivery(11L, "worker-a"))
            .thenReturn(Optional.of(snapshot(fixture.cipher)));
        when(fixture.client.sendSubscriptionMessage(
            org.mockito.ArgumentMatchers.any(WeChatMiniProgramClient.SubscriptionMessage.class)
        )).thenReturn(new WeChatMiniProgramClient.SubscriptionDeliveryResult(false, 43101));

        fixture.service.deliver(new ClaimedNotification(11L, "ntf_opaque", 1, "worker-a"));

        verify(fixture.repository).markUnavailable(
            11L,
            "worker-a",
            "WECHAT_43101",
            NOW
        );
        verify(fixture.repository, never()).markRetry(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    private static Fixture fixture() {
        MessageNotificationDeliveryRepository repository =
            mock(MessageNotificationDeliveryRepository.class);
        ProjectAuthorizationApplicationService authorization =
            mock(ProjectAuthorizationApplicationService.class);
        WeChatMiniProgramClient client = mock(WeChatMiniProgramClient.class);
        CollaborationMessagingNotificationProperties properties =
            new CollaborationMessagingNotificationProperties();
        properties.setEnabled(true);
        properties.setWorkerEnabled(true);
        properties.setTemplateId("template-1");
        properties.setPagePath("pages/messages/conversation");
        properties.setSubjectEncryptionKey("candidate-key");
        properties.setProjectField("thing1");
        properties.setSenderField("thing2");
        properties.setTypeField("phrase3");
        properties.setTimeField("time4");
        ProviderSubjectCipher cipher = new ProviderSubjectCipher(properties);
        return new Fixture(
            repository,
            authorization,
            client,
            cipher,
            new MessageNotificationDeliveryService(
                repository,
                authorization,
                client,
                cipher,
                properties,
                Clock.fixed(NOW, ZoneOffset.UTC)
            )
        );
    }

    private static DeliverySnapshot snapshot(ProviderSubjectCipher cipher) {
        ProviderSubjectCipher.EncryptedSubject encrypted = cipher.encrypt("openid-sensitive");
        return new DeliverySnapshot(
            11L,
            "ntf_opaque",
            503L,
            "示范项目",
            "cnv_opaque",
            MessageNotificationOutboxRepository.NotificationType.MENTION,
            42L,
            "张三",
            NOW.minusSeconds(5),
            true,
            encrypted.ciphertext(),
            encrypted.version()
        );
    }

    private record Fixture(
        MessageNotificationDeliveryRepository repository,
        ProjectAuthorizationApplicationService authorization,
        WeChatMiniProgramClient client,
        ProviderSubjectCipher cipher,
        MessageNotificationDeliveryService service
    ) {
    }
}
