package com.zhuoyu.delivery.mobile.messaging;

import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationSummary;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.DirectConversationResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionCandidateListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.Message;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MessagePage;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ReadPositionResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageRequest;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.SendMessageResponse;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingAccessGuard.Action;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingAccessGuard.ProjectAccess;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingCursorCodec.Cursor;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingCursorCodec.Kind;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.InboxItem;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.InboxResponse;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.MentionItem;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.MentionPage;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.NotificationDeliveryState;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.NotificationPreferenceRequest;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.NotificationStatus;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.ProjectUnreadSummary;
import com.zhuoyu.delivery.mobile.messaging.MobileMessagingDtos.UnreadSummaryResponse;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class MobileMessagingService {

    private static final int DEFAULT_LIMIT = 30;
    private static final int MAX_LIMIT = 100;
    private static final int PROJECT_PAGE_SIZE = 50;
    private static final int MAX_PROJECT_ITEMS = 1_000;

    private static final Comparator<InboxItem> INBOX_ORDER =
        Comparator.comparing(MobileMessagingService::conversationTime)
            .reversed()
            .thenComparing(item -> item.project().projectId())
            .thenComparing(item -> item.conversation().conversationId());
    private static final Comparator<MentionItem> MENTION_ORDER =
        Comparator.comparing((MentionItem item) -> item.message().createdAt())
            .reversed()
            .thenComparing(item -> item.project().projectId())
            .thenComparing(item -> item.message().messageId());

    private final MobileMessagingAccessGuard accessGuard;
    private final CollaborationMessagingService collaboration;
    private final MobileMessagingCursorCodec cursors;
    private final MobileNotificationPreferencePort notificationPreferences;
    private final CollaborationMessagingNotificationProperties notificationProperties;

    public MobileMessagingService(
        MobileMessagingAccessGuard accessGuard,
        CollaborationMessagingService collaboration,
        MobileMessagingCursorCodec cursors
    ) {
        this(
            accessGuard,
            collaboration,
            cursors,
            MobileNotificationPreferencePort.unavailable(),
            new CollaborationMessagingNotificationProperties()
        );
    }

    @Autowired
    public MobileMessagingService(
        MobileMessagingAccessGuard accessGuard,
        CollaborationMessagingService collaboration,
        MobileMessagingCursorCodec cursors,
        MobileNotificationPreferencePort notificationPreferences,
        CollaborationMessagingNotificationProperties notificationProperties
    ) {
        this.accessGuard = accessGuard;
        this.collaboration = collaboration;
        this.cursors = cursors;
        this.notificationPreferences = notificationPreferences;
        this.notificationProperties = notificationProperties;
    }

    public InboxResponse inbox(
        CurrentMobileSession current,
        String cursor,
        String afterCursor,
        int limit
    ) {
        requireExclusiveCursors(cursor, afterCursor);
        int pageSize = normalizeLimit(limit);
        List<ProjectAccess> projects = accessGuard.listReadableProjects(current);
        String fingerprint = membershipFingerprint(projects);
        if (hasText(afterCursor)) {
            Cursor decoded = cursors.decode(
                afterCursor,
                Kind.INBOX_UPDATES,
                current.principal().userId(),
                current.principal().authVersion(),
                fingerprint
            );
            return incrementalInbox(current, projects, fingerprint, decoded, pageSize);
        }
        Cursor decoded = hasText(cursor)
            ? cursors.decode(
                cursor,
                Kind.INBOX_HISTORY,
                current.principal().userId(),
                current.principal().authVersion(),
                fingerprint
            )
            : null;
        return historicalInbox(current, projects, fingerprint, decoded, pageSize);
    }

    public UnreadSummaryResponse unreadSummary(CurrentMobileSession current) {
        List<ProjectAccess> projects = accessGuard.listReadableProjects(current);
        List<ProjectUnreadSummary> summaries = new ArrayList<>();
        long unread = 0;
        long mentions = 0;
        for (ProjectAccess project : projects) {
            com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.UnreadSummaryResponse value =
                translate(
                    () -> collaboration.getUnreadSummaryWithContext(
                        project.context().projectId(),
                        project.context()
                    ),
                    Action.VIEW
                );
            unread += value.unreadCount();
            mentions += value.mentionCount();
            summaries.add(new ProjectUnreadSummary(
                project.project(),
                value.unreadCount(),
                value.mentionCount()
            ));
        }
        return new UnreadSummaryResponse(unread, mentions, summaries);
    }

    public MentionPage mentions(
        CurrentMobileSession current,
        String cursor,
        String afterCursor,
        int limit
    ) {
        requireExclusiveCursors(cursor, afterCursor);
        int pageSize = normalizeLimit(limit);
        List<ProjectAccess> projects = accessGuard.listReadableProjects(current);
        String fingerprint = membershipFingerprint(projects);
        if (hasText(afterCursor)) {
            Cursor decoded = cursors.decode(
                afterCursor,
                Kind.MENTION_UPDATES,
                current.principal().userId(),
                current.principal().authVersion(),
                fingerprint
            );
            return incrementalMentions(current, projects, fingerprint, decoded, pageSize);
        }
        Cursor decoded = hasText(cursor)
            ? cursors.decode(
                cursor,
                Kind.MENTION_HISTORY,
                current.principal().userId(),
                current.principal().authVersion(),
                fingerprint
            )
            : null;
        return historicalMentions(current, projects, fingerprint, decoded, pageSize);
    }

    public NotificationStatus notificationPreference(CurrentMobileSession current) {
        accessGuard.listReadableProjects(current);
        return notificationStatus(
            notificationPreferences.find(current.principal().userId())
        );
    }

    public NotificationStatus updateNotificationPreference(
        CurrentMobileSession current,
        NotificationPreferenceRequest request
    ) {
        accessGuard.listReadableProjects(current);
        if (request == null) {
            throw new BusinessException(
                "MOBILE_MESSAGING_NOTIFICATION_UNAVAILABLE",
                "通知偏好请求不能为空",
                HttpStatus.BAD_REQUEST
            );
        }
        return notificationStatus(notificationPreferences.update(
            current.principal().userId(),
            request.enabled()
        ));
    }

    public ConversationListResponse listConversations(
        CurrentMobileSession current,
        Long projectId,
        String cursor,
        String afterCursor,
        int limit
    ) {
        ProjectAccess access = accessGuard.require(current, projectId, Action.VIEW);
        return translate(
            () -> collaboration.listConversationsWithContext(
                projectId,
                access.context(),
                cursor,
                afterCursor,
                limit
            ),
            Action.VIEW
        );
    }

    public DirectConversationResponse openDirectConversation(
        CurrentMobileSession current,
        Long projectId,
        DirectConversationRequest request
    ) {
        ProjectAccess access = accessGuard.require(current, projectId, Action.SEND);
        return translate(
            () -> collaboration.openDirectConversationWithContext(
                projectId,
                access.context(),
                request
            ),
            Action.SEND
        );
    }

    public MessagePage listMessages(
        CurrentMobileSession current,
        Long projectId,
        String conversationId,
        String beforeCursor,
        String afterCursor,
        int limit
    ) {
        ProjectAccess access = accessGuard.require(current, projectId, Action.VIEW);
        return translate(
            () -> collaboration.listMessagesWithContext(
                projectId,
                conversationId,
                access.context(),
                beforeCursor,
                afterCursor,
                limit
            ),
            Action.VIEW
        );
    }

    public SendMessageResponse sendMessage(
        CurrentMobileSession current,
        Long projectId,
        String conversationId,
        SendMessageRequest request
    ) {
        ProjectAccess access = accessGuard.require(current, projectId, Action.SEND);
        return translate(
            () -> collaboration.sendMessageWithContext(
                projectId,
                conversationId,
                access.context(),
                request
            ),
            Action.SEND
        );
    }

    public ReadPositionResponse updateReadPosition(
        CurrentMobileSession current,
        Long projectId,
        String conversationId,
        ReadPositionRequest request
    ) {
        ProjectAccess access = accessGuard.require(current, projectId, Action.VIEW);
        return translate(
            () -> collaboration.updateReadPositionWithContext(
                projectId,
                conversationId,
                access.context(),
                request
            ),
            Action.VIEW
        );
    }

    public MentionCandidateListResponse listMentionCandidates(
        CurrentMobileSession current,
        Long projectId,
        String query,
        int limit
    ) {
        ProjectAccess access = accessGuard.require(current, projectId, Action.SEND);
        return translate(
            () -> collaboration.listMentionCandidatesWithContext(
                projectId,
                access.context(),
                query,
                limit
            ),
            Action.SEND
        );
    }

    private InboxResponse historicalInbox(
        CurrentMobileSession current,
        List<ProjectAccess> projects,
        String fingerprint,
        Cursor cursor,
        int limit
    ) {
        List<InboxItem> items = new ArrayList<>();
        Map<String, String> updates = new LinkedHashMap<>();
        for (ProjectAccess project : projects) {
            String projectCursor = null;
            int collected = 0;
            do {
                String requestCursor = projectCursor;
                ConversationListResponse response = translate(
                    () -> collaboration.listConversationsWithContext(
                        project.context().projectId(),
                        project.context(),
                        requestCursor,
                        null,
                        PROJECT_PAGE_SIZE
                    ),
                    Action.VIEW
                );
                response.items().forEach(conversation ->
                    items.add(new InboxItem(project.project(), conversation)));
                collected += response.items().size();
                updates.put(project.project().projectId(), response.incrementalCursor());
                projectCursor = response.nextCursor();
                if (!response.hasMore()) {
                    projectCursor = null;
                }
            } while (hasText(projectCursor) && collected < MAX_PROJECT_ITEMS);
        }
        items.sort(INBOX_ORDER);
        if (cursor != null) {
            items.removeIf(item -> !isAfterInboxMarker(item, cursor));
        }
        boolean hasMore = items.size() > limit;
        List<InboxItem> page = hasMore
            ? List.copyOf(items.subList(0, limit))
            : List.copyOf(items);
        String nextCursor = hasMore && !page.isEmpty()
            ? encodeInboxHistoryCursor(current, fingerprint, page.getLast())
            : null;
        return new InboxResponse(
            page,
            nextCursor,
            encodeUpdatesCursor(current, fingerprint, Kind.INBOX_UPDATES, updates),
            hasMore
        );
    }

    private InboxResponse incrementalInbox(
        CurrentMobileSession current,
        List<ProjectAccess> projects,
        String fingerprint,
        Cursor cursor,
        int limit
    ) {
        List<InboxItem> items = new ArrayList<>();
        Map<String, String> updates = new LinkedHashMap<>(cursor.projectCursors());
        boolean hasMore = false;
        int remaining = limit;
        for (int index = 0; index < projects.size() && remaining > 0; index++) {
            ProjectAccess project = projects.get(index);
            int projectLimit = Math.max(
                1,
                remaining / Math.max(1, projects.size() - index)
            );
            ConversationListResponse response = translate(
                () -> collaboration.listConversationsWithContext(
                    project.context().projectId(),
                    project.context(),
                    null,
                    cursor.projectCursors().get(project.project().projectId()),
                    projectLimit
                ),
                Action.VIEW
            );
            response.items().forEach(conversation ->
                items.add(new InboxItem(project.project(), conversation)));
            remaining -= response.items().size();
            updates.put(project.project().projectId(), response.incrementalCursor());
            hasMore = hasMore || response.hasMore();
        }
        items.sort(INBOX_ORDER);
        return new InboxResponse(
            List.copyOf(items),
            null,
            encodeUpdatesCursor(current, fingerprint, Kind.INBOX_UPDATES, updates),
            hasMore
        );
    }

    private MentionPage historicalMentions(
        CurrentMobileSession current,
        List<ProjectAccess> projects,
        String fingerprint,
        Cursor cursor,
        int limit
    ) {
        List<MentionItem> items = new ArrayList<>();
        Map<String, String> updates = new LinkedHashMap<>();
        for (ProjectAccess project : projects) {
            String projectCursor = null;
            int collected = 0;
            do {
                String requestCursor = projectCursor;
                com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionPage response =
                    translate(
                        () -> collaboration.listMentionsWithContext(
                            project.context().projectId(),
                            project.context(),
                            requestCursor,
                            null,
                            PROJECT_PAGE_SIZE
                        ),
                        Action.VIEW
                    );
                response.items().forEach(message ->
                    items.add(new MentionItem(project.project(), message)));
                collected += response.items().size();
                updates.put(project.project().projectId(), response.incrementalCursor());
                projectCursor = response.olderCursor();
                if (!response.hasOlder()) {
                    projectCursor = null;
                }
            } while (hasText(projectCursor) && collected < MAX_PROJECT_ITEMS);
        }
        items.sort(MENTION_ORDER);
        if (cursor != null) {
            items.removeIf(item -> !isAfterMentionMarker(item, cursor));
        }
        boolean hasOlder = items.size() > limit;
        List<MentionItem> page = hasOlder
            ? List.copyOf(items.subList(0, limit))
            : List.copyOf(items);
        String olderCursor = hasOlder && !page.isEmpty()
            ? encodeMentionHistoryCursor(current, fingerprint, page.getLast())
            : null;
        return new MentionPage(
            page,
            olderCursor,
            encodeUpdatesCursor(current, fingerprint, Kind.MENTION_UPDATES, updates),
            hasOlder,
            false
        );
    }

    private MentionPage incrementalMentions(
        CurrentMobileSession current,
        List<ProjectAccess> projects,
        String fingerprint,
        Cursor cursor,
        int limit
    ) {
        List<MentionItem> items = new ArrayList<>();
        Map<String, String> updates = new LinkedHashMap<>(cursor.projectCursors());
        boolean hasMore = false;
        int remaining = limit;
        for (int index = 0; index < projects.size() && remaining > 0; index++) {
            ProjectAccess project = projects.get(index);
            int projectLimit = Math.max(
                1,
                remaining / Math.max(1, projects.size() - index)
            );
            com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.MentionPage response =
                translate(
                    () -> collaboration.listMentionsWithContext(
                        project.context().projectId(),
                        project.context(),
                        null,
                        cursor.projectCursors().get(project.project().projectId()),
                        projectLimit
                    ),
                    Action.VIEW
                );
            response.items().forEach(message ->
                items.add(new MentionItem(project.project(), message)));
            remaining -= response.items().size();
            updates.put(project.project().projectId(), response.incrementalCursor());
            hasMore = hasMore || response.hasMore();
        }
        items.sort(MENTION_ORDER);
        return new MentionPage(
            List.copyOf(items),
            null,
            encodeUpdatesCursor(current, fingerprint, Kind.MENTION_UPDATES, updates),
            false,
            hasMore
        );
    }

    private String encodeInboxHistoryCursor(
        CurrentMobileSession current,
        String fingerprint,
        InboxItem item
    ) {
        return cursors.encode(new Cursor(
            Kind.INBOX_HISTORY,
            current.principal().userId(),
            current.principal().authVersion(),
            fingerprint,
            conversationTime(item).toEpochMilli(),
            item.project().projectId(),
            item.conversation().conversationId(),
            Map.of()
        ));
    }

    private String encodeMentionHistoryCursor(
        CurrentMobileSession current,
        String fingerprint,
        MentionItem item
    ) {
        return cursors.encode(new Cursor(
            Kind.MENTION_HISTORY,
            current.principal().userId(),
            current.principal().authVersion(),
            fingerprint,
            item.message().createdAt().toEpochMilli(),
            item.project().projectId(),
            item.message().messageId(),
            Map.of()
        ));
    }

    private String encodeUpdatesCursor(
        CurrentMobileSession current,
        String fingerprint,
        Kind kind,
        Map<String, String> projectCursors
    ) {
        Map<String, String> nonNull = new LinkedHashMap<>();
        projectCursors.forEach((projectId, value) -> {
            if (hasText(projectId) && hasText(value)) {
                nonNull.put(projectId, value);
            }
        });
        return cursors.encode(new Cursor(
            kind,
            current.principal().userId(),
            current.principal().authVersion(),
            fingerprint,
            0L,
            "",
            "",
            nonNull
        ));
    }

    private static boolean isAfterInboxMarker(InboxItem item, Cursor marker) {
        return isAfterMarker(
            conversationTime(item).toEpochMilli(),
            item.project().projectId(),
            item.conversation().conversationId(),
            marker
        );
    }

    private static boolean isAfterMentionMarker(MentionItem item, Cursor marker) {
        return isAfterMarker(
            item.message().createdAt().toEpochMilli(),
            item.project().projectId(),
            item.message().messageId(),
            marker
        );
    }

    private static boolean isAfterMarker(
        long epochMillis,
        String projectId,
        String resourceId,
        Cursor marker
    ) {
        if (epochMillis != marker.sortEpochMillis()) {
            return epochMillis < marker.sortEpochMillis();
        }
        int projectOrder = projectId.compareTo(marker.sortProjectId());
        if (projectOrder != 0) {
            return projectOrder > 0;
        }
        return resourceId.compareTo(marker.sortResourceId()) > 0;
    }

    private static Instant conversationTime(InboxItem item) {
        Message message = item.conversation().lastMessage();
        return message == null || message.createdAt() == null
            ? Instant.EPOCH
            : message.createdAt();
    }

    private static String membershipFingerprint(List<ProjectAccess> projects) {
        String payload = projects.stream()
            .sorted(Comparator.comparing(access -> access.project().projectId()))
            .map(access -> String.join(
                ":",
                access.project().projectId(),
                Objects.toString(access.context().memberId(), ""),
                Long.toString(access.context().memberAuthVersion())
            ))
            .reduce((left, right) -> left + "|" + right)
            .orElse("");
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static int normalizeLimit(int limit) {
        return limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
    }

    private NotificationStatus notificationStatus(
        MobileNotificationPreferencePort.Preference preference
    ) {
        if (!preference.enabled()) {
            return new NotificationStatus(
                false,
                NotificationDeliveryState.DISABLED,
                "WECHAT_NOTIFICATION_DISABLED"
            );
        }
        if (!preference.providerSubjectBound()) {
            return new NotificationStatus(
                true,
                NotificationDeliveryState.NOT_BOUND,
                "WECHAT_IDENTITY_NOT_BOUND"
            );
        }
        if (!notificationProperties.isEnabled()
            || !hasText(notificationProperties.getTemplateId())
            || !hasText(notificationProperties.getSubjectEncryptionKey())) {
            return new NotificationStatus(
                true,
                NotificationDeliveryState.UNAVAILABLE,
                "WECHAT_NOTIFICATION_NOT_CONFIGURED"
            );
        }
        return new NotificationStatus(
            true,
            NotificationDeliveryState.READY,
            null
        );
    }

    private static void requireExclusiveCursors(String cursor, String afterCursor) {
        if (hasText(cursor) && hasText(afterCursor)) {
            throw new BusinessException(
                "MOBILE_MESSAGING_CURSOR_INVALID",
                "历史游标和增量游标不能同时使用",
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static <T> T translate(Supplier<T> operation, Action action) {
        try {
            return operation.get();
        } catch (BusinessException exception) {
            throw translate(exception, action);
        }
    }

    private static BusinessException translate(BusinessException exception, Action action) {
        return switch (exception.getCode()) {
            case "COLLAB_ACTION_FORBIDDEN", "CORE_PROJECT_PERMISSION_FORBIDDEN" ->
                new BusinessException(
                    action == Action.SEND
                        ? "MOBILE_MESSAGING_SEND_FORBIDDEN"
                        : "MOBILE_MESSAGING_VIEW_FORBIDDEN",
                    action == Action.SEND
                        ? "当前项目角色无权发送消息"
                        : "当前项目角色无权查看消息",
                    HttpStatus.FORBIDDEN
                );
            case "COLLAB_CONVERSATION_NOT_FOUND" -> new BusinessException(
                "MOBILE_MESSAGING_CONVERSATION_UNAVAILABLE",
                "目标对话不存在或已无权访问",
                HttpStatus.NOT_FOUND
            );
            case "COLLAB_MEMBER_NOT_FOUND", "COLLAB_MESSAGE_MENTION_INVALID" ->
                new BusinessException(
                    "MOBILE_MESSAGING_MEMBER_UNAVAILABLE",
                    "目标员工不存在或已不可联系",
                    HttpStatus.NOT_FOUND
                );
            case "COLLAB_MESSAGE_RATE_LIMITED" -> new BusinessException(
                "MOBILE_MESSAGING_RATE_LIMITED",
                "消息发送过于频繁，请稍后重试",
                HttpStatus.TOO_MANY_REQUESTS
            );
            case "COLLAB_MESSAGE_IDEMPOTENCY_CONFLICT" -> new BusinessException(
                "MOBILE_MESSAGING_IDEMPOTENCY_CONFLICT",
                "相同消息编号已用于不同内容",
                HttpStatus.CONFLICT
            );
            case "COLLAB_MESSAGE_CURSOR_INVALID" -> new BusinessException(
                "MOBILE_MESSAGING_CURSOR_INVALID",
                "消息游标无效或权限已发生变化",
                HttpStatus.BAD_REQUEST
            );
            default -> exception;
        };
    }
}
