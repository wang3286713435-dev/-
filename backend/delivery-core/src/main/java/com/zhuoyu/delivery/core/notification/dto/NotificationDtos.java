package com.zhuoyu.delivery.core.notification.dto;

import java.time.Instant;
import java.util.List;

public final class NotificationDtos {

    private NotificationDtos() {
    }

    public record NotificationListResponse(
        List<NotificationItemResponse> items,
        long unreadCount
    ) {
    }

    public record NotificationUnreadCountResponse(
        long unreadCount
    ) {
    }

    public record NotificationItemResponse(
        Long id,
        String notificationCode,
        String type,
        String severity,
        String title,
        String message,
        String sourceModule,
        String actionLabel,
        String actionUrl,
        boolean active,
        boolean read,
        Instant createdAt,
        Instant updatedAt,
        Instant readAt,
        Instant resolvedAt
    ) {
    }
}
