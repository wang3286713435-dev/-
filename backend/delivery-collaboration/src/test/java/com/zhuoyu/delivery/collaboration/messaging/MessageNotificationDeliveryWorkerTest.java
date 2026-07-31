package com.zhuoyu.delivery.collaboration.messaging;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.ClaimedNotification;
import java.util.List;
import org.junit.jupiter.api.Test;

class MessageNotificationDeliveryWorkerTest {

    @Test
    void doesNothingWhenTemplateOrWorkerGateIsClosed() {
        MessageNotificationDeliveryService service =
            mock(MessageNotificationDeliveryService.class);
        MessageNotificationDeliveryWorker worker = new MessageNotificationDeliveryWorker(
            service,
            new CollaborationMessagingNotificationProperties()
        );

        worker.tick();

        verify(service, never()).claim(anyString());
    }

    @Test
    void isolatesOneFailedDeliveryAndContinuesTheClaimedBatch() {
        MessageNotificationDeliveryService service =
            mock(MessageNotificationDeliveryService.class);
        CollaborationMessagingNotificationProperties properties = configured();
        ClaimedNotification first = new ClaimedNotification(11L, "ntf_first", 1, "owner");
        ClaimedNotification second = new ClaimedNotification(12L, "ntf_second", 1, "owner");
        when(service.claim(anyString())).thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("candidate failure"))
            .when(service).deliver(first);
        MessageNotificationDeliveryWorker worker =
            new MessageNotificationDeliveryWorker(service, properties);

        worker.tick();

        verify(service).deliver(first);
        verify(service).deliver(second);
    }

    private static CollaborationMessagingNotificationProperties configured() {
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
        return properties;
    }
}
