package com.zhuoyu.delivery.collaboration.messaging.datahub;

import com.zhuoyu.delivery.collaboration.messaging.CollaborationMessagingService;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationListResponse;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.ConversationSummary;
import com.zhuoyu.delivery.collaboration.messaging.MessagingDtos.Message;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingAccessGuard.ProjectAccess;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingAccessGuard.ReadableProjects;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingCursorCodec.Marker;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.InboxItem;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.InboxResponse;
import com.zhuoyu.delivery.collaboration.messaging.datahub.DataHubMessagingDtos.UnreadSummary;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class DataHubMessagingQueryService implements DataHubMessagingQuery {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;
    private static final int PROJECT_PAGE_SIZE = 50;
    private static final int MAX_PROJECT_ITEMS = 1_000;
    private static final Comparator<InboxItem> INBOX_ORDER =
        Comparator.comparing(DataHubMessagingQueryService::conversationTime)
            .reversed()
            .thenComparing(item -> item.project().projectId())
            .thenComparing(item -> item.conversation().conversationId());

    private final DataHubMessagingAccessGuard access;
    private final CollaborationMessagingService collaboration;
    private final DataHubMessagingCursorCodec cursors;

    public DataHubMessagingQueryService(
        DataHubMessagingAccessGuard access,
        CollaborationMessagingService collaboration,
        DataHubMessagingCursorCodec cursors
    ) {
        this.access = access;
        this.collaboration = collaboration;
        this.cursors = cursors;
    }

    @Override
    public InboxResponse inbox(String cursor, int limit) {
        int pageSize = normalizeLimit(limit);
        ReadableProjects readable = access.currentReadableProjects();
        String fingerprint = membershipFingerprint(readable.projects());
        Marker marker = hasText(cursor)
            ? cursors.decode(
                cursor,
                readable.principal().userId(),
                readable.principal().authVersion(),
                fingerprint
            )
            : null;
        List<InboxItem> items = loadConversations(
            readable.projects(),
            marker,
            pageSize + 1
        );
        items.sort(INBOX_ORDER);
        boolean hasMore = items.size() > pageSize;
        List<InboxItem> page = hasMore
            ? List.copyOf(items.subList(0, pageSize))
            : List.copyOf(items);
        String nextCursor = hasMore && !page.isEmpty()
            ? cursors.encode(markerFor(readable, fingerprint, page.getLast()))
            : null;
        return new InboxResponse(page, nextCursor, hasMore);
    }

    @Override
    public UnreadSummary unreadSummary() {
        ReadableProjects readable = access.currentReadableProjects();
        long unread = 0;
        long mentions = 0;
        for (ProjectAccess project : readable.projects()) {
            var summary = collaboration.getUnreadSummaryWithContext(
                project.context().projectId(),
                project.context()
            );
            requireProjectScope(project, summary.projectId());
            unread += summary.unreadCount();
            mentions += summary.mentionCount();
        }
        return new UnreadSummary(unread, mentions);
    }

    private List<InboxItem> loadConversations(
        List<ProjectAccess> projects,
        Marker marker,
        int perProjectLimit
    ) {
        List<InboxItem> items = new ArrayList<>();
        for (ProjectAccess project : projects) {
            String projectCursor = null;
            int collected = 0;
            int eligible = 0;
            do {
                ConversationListResponse response = collaboration.listConversationsWithContext(
                    project.context().projectId(),
                    project.context(),
                    projectCursor,
                    null,
                    PROJECT_PAGE_SIZE
                );
                requireProjectScope(project, response.projectId());
                for (ConversationSummary conversation : response.items()) {
                    InboxItem item = new InboxItem(project.project(), conversation);
                    if (marker == null || isAfterMarker(item, marker)) {
                        items.add(item);
                        eligible += 1;
                    }
                    if (eligible >= perProjectLimit) break;
                }
                collected += response.items().size();
                projectCursor = response.hasMore() && eligible < perProjectLimit
                    ? response.nextCursor()
                    : null;
            } while (hasText(projectCursor) && collected < MAX_PROJECT_ITEMS);
        }
        return items;
    }

    private static void requireProjectScope(ProjectAccess project, Long responseProjectId) {
        if (!Objects.equals(project.project().projectId(), responseProjectId)) {
            throw new IllegalStateException("collaboration message project scope mismatch");
        }
    }

    private static Marker markerFor(
        ReadableProjects readable,
        String fingerprint,
        InboxItem item
    ) {
        return new Marker(
            readable.principal().userId(),
            readable.principal().authVersion(),
            fingerprint,
            conversationTime(item).toEpochMilli(),
            item.project().projectId(),
            item.conversation().conversationId()
        );
    }

    private static boolean isAfterMarker(InboxItem item, Marker marker) {
        long epochMillis = conversationTime(item).toEpochMilli();
        if (epochMillis != marker.sortEpochMillis()) {
            return epochMillis < marker.sortEpochMillis();
        }
        int projectOrder = item.project().projectId().compareTo(marker.sortProjectId());
        if (projectOrder != 0) {
            return projectOrder > 0;
        }
        return item.conversation().conversationId().compareTo(marker.sortConversationId()) > 0;
    }

    private static Instant conversationTime(InboxItem item) {
        ConversationSummary conversation = item.conversation();
        Message message = conversation == null ? null : conversation.lastMessage();
        return message == null || message.createdAt() == null
            ? Instant.EPOCH
            : message.createdAt();
    }

    private static String membershipFingerprint(List<ProjectAccess> projects) {
        String payload = projects.stream()
            .sorted(Comparator.comparing(access -> access.project().projectId()))
            .map(access -> String.join(
                ":",
                Long.toString(access.project().projectId()),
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

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
