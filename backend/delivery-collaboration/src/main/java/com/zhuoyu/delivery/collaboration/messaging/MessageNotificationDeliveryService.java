package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectCipher;
import com.zhuoyu.delivery.collaboration.identity.provider.WeChatMiniProgramClient;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.ClaimedNotification;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.DeliverySnapshot;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.NotificationType;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class MessageNotificationDeliveryService {

    private static final String CHAT_VIEW = "CHAT:VIEW:PROJECT";
    private static final String PROJECT_SCOPE = "PROJECT";
    private static final DateTimeFormatter NOTIFICATION_TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));

    private final MessageNotificationDeliveryRepository repository;
    private final ProjectAuthorizationApplicationService authorization;
    private final WeChatMiniProgramClient client;
    private final ProviderSubjectCipher cipher;
    private final CollaborationMessagingNotificationProperties properties;
    private final Clock clock;

    public MessageNotificationDeliveryService(
        MessageNotificationDeliveryRepository repository,
        ProjectAuthorizationApplicationService authorization,
        WeChatMiniProgramClient client,
        ProviderSubjectCipher cipher,
        CollaborationMessagingNotificationProperties properties,
        Clock clock
    ) {
        this.repository = repository;
        this.authorization = authorization;
        this.client = client;
        this.cipher = cipher;
        this.properties = properties;
        this.clock = clock;
    }

    public List<ClaimedNotification> claim(String leaseOwner) {
        Instant now = clock.instant();
        return repository.claim(
            leaseOwner,
            now,
            now.plusSeconds(Math.max(10, properties.getLeaseSeconds())),
            Math.max(1, properties.getClaimLimit())
        );
    }

    public void deliver(ClaimedNotification claimed) {
        Instant now = clock.instant();
        if (!properties.isDeliveryConfigured()) {
            repository.markUnavailable(
                claimed.id(),
                claimed.leaseOwner(),
                "NOTIFICATION_CONFIGURATION_MISSING",
                now
            );
            return;
        }
        DeliverySnapshot snapshot = repository.findDelivery(
            claimed.id(),
            claimed.leaseOwner()
        ).orElse(null);
        if (snapshot == null) {
            repository.markCancelled(
                claimed.id(),
                claimed.leaseOwner(),
                "PROJECT_ACCESS_REVOKED",
                now
            );
            return;
        }
        if (!snapshot.preferenceEnabled()) {
            repository.markUnavailable(
                claimed.id(),
                claimed.leaseOwner(),
                "SUBSCRIPTION_DISABLED",
                now
            );
            return;
        }
        try {
            authorization.requireAllowed(
                snapshot.recipientUserId(),
                snapshot.projectId(),
                CHAT_VIEW,
                PROJECT_SCOPE
            );
        } catch (BusinessException exception) {
            repository.markCancelled(
                claimed.id(),
                claimed.leaseOwner(),
                "PROJECT_ACCESS_REVOKED",
                now
            );
            return;
        }
        String providerSubject;
        try {
            if (snapshot.subjectCiphertext() == null
                || snapshot.subjectCipherVersion() == null) {
                throw new IllegalArgumentException("Provider identity is not encrypted");
            }
            providerSubject = cipher.decrypt(
                snapshot.subjectCiphertext(),
                snapshot.subjectCipherVersion()
            );
        } catch (IllegalArgumentException exception) {
            repository.markUnavailable(
                claimed.id(),
                claimed.leaseOwner(),
                "WECHAT_IDENTITY_UNAVAILABLE",
                now
            );
            return;
        }

        try {
            WeChatMiniProgramClient.SubscriptionDeliveryResult result =
                client.sendSubscriptionMessage(toMessage(snapshot, providerSubject));
            if (result.success()) {
                repository.markSent(
                    claimed.id(),
                    claimed.leaseOwner(),
                    now
                );
                return;
            }
            repository.markUnavailable(
                claimed.id(),
                claimed.leaseOwner(),
                "WECHAT_" + result.errorCode(),
                now
            );
        } catch (BusinessException exception) {
            if ("COLLABORATION_IDENTITY_PROVIDER_UNAVAILABLE".equals(exception.getCode())) {
                retryOrFail(claimed, "WECHAT_TRANSPORT_FAILURE", now);
                return;
            }
            repository.markUnavailable(
                claimed.id(),
                claimed.leaseOwner(),
                "WECHAT_PROVIDER_REJECTED",
                now
            );
        } catch (RuntimeException exception) {
            retryOrFail(claimed, "DELIVERY_FAILURE", now);
        }
    }

    private void retryOrFail(
        ClaimedNotification claimed,
        String errorCode,
        Instant now
    ) {
        if (claimed.attemptCount() >= Math.max(1, properties.getMaxAttempts())) {
            repository.markFailed(
                claimed.id(),
                claimed.leaseOwner(),
                errorCode,
                now
            );
            return;
        }
        long base = Math.max(1, properties.getRetryBaseSeconds());
        long multiplier = 1L << Math.min(5, Math.max(0, claimed.attemptCount() - 1));
        Duration delay = Duration.ofSeconds(Math.min(900, base * multiplier));
        repository.markRetry(
            claimed.id(),
            claimed.leaseOwner(),
            errorCode,
            now.plus(delay),
            now
        );
    }

    private WeChatMiniProgramClient.SubscriptionMessage toMessage(
        DeliverySnapshot snapshot,
        String providerSubject
    ) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put(properties.getProjectField(), truncate(snapshot.projectName(), 20));
        data.put(properties.getSenderField(), truncate(snapshot.senderDisplayName(), 20));
        data.put(properties.getTypeField(), snapshot.notificationType() == NotificationType.MENTION
            ? "有人提及你"
            : "一对一消息");
        data.put(properties.getTimeField(), NOTIFICATION_TIME.format(snapshot.occurredAt()));
        return new WeChatMiniProgramClient.SubscriptionMessage(
            providerSubject,
            properties.getTemplateId(),
            conversationPage(snapshot),
            properties.getMiniProgramState(),
            properties.getLanguage(),
            data,
            snapshot.occurredAt()
        );
    }

    private String conversationPage(DeliverySnapshot snapshot) {
        String separator = properties.getPagePath().contains("?") ? "&" : "?";
        return properties.getPagePath()
            + separator
            + "projectId="
            + encode(Long.toString(snapshot.projectId()))
            + "&conversationId="
            + encode(snapshot.conversationPublicId());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String truncate(String value, int codePointLimit) {
        String normalized = value == null ? "" : value.strip();
        int count = normalized.codePointCount(0, normalized.length());
        if (count <= codePointLimit) {
            return normalized;
        }
        return normalized.substring(
            0,
            normalized.offsetByCodePoints(0, codePointLimit)
        );
    }
}
