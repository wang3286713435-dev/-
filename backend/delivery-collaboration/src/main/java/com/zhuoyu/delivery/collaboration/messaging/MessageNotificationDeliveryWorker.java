package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!main-directory-v82-candidate")
public class MessageNotificationDeliveryWorker {

    private static final Logger log =
        LoggerFactory.getLogger(MessageNotificationDeliveryWorker.class);
    private final MessageNotificationDeliveryService service;
    private final CollaborationMessagingNotificationProperties properties;
    private final String leaseOwner;

    public MessageNotificationDeliveryWorker(
        MessageNotificationDeliveryService service,
        CollaborationMessagingNotificationProperties properties
    ) {
        this.service = service;
        this.properties = properties;
        this.leaseOwner = "msg-notify:"
            + ManagementFactory.getRuntimeMXBean().getName()
            + ":"
            + UUID.randomUUID();
    }

    @Scheduled(
        fixedDelayString =
            "${delivery.collaboration.messaging.notifications.poll-delay-millis:5000}"
    )
    public void tick() {
        if (!properties.isDeliveryConfigured()) {
            return;
        }
        List<MessageNotificationDeliveryRepository.ClaimedNotification> claimed;
        try {
            claimed = service.claim(leaseOwner);
        } catch (RuntimeException exception) {
            log.warn(
                "Messaging notification worker failed stage=CLAIM errcode=INTERNAL_FAILURE"
            );
            return;
        }
        for (MessageNotificationDeliveryRepository.ClaimedNotification notification : claimed) {
            try {
                service.deliver(notification);
            } catch (RuntimeException exception) {
                log.warn(
                    "Messaging notification worker failed stage=DELIVER errcode=INTERNAL_FAILURE attempts={}",
                    notification.attemptCount()
                );
            }
        }
    }
}
