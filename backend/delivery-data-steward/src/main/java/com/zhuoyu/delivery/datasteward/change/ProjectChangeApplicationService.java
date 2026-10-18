package com.zhuoyu.delivery.datasteward.change;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeDtos.ProjectChangeDto;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeDtos.ProjectChangeEventType;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeDtos.ProjectChangeResourceType;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeDtos.ProjectChangesDto;
import com.zhuoyu.delivery.datasteward.change.ProjectChangeRepository.RawProjectEvent;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class ProjectChangeApplicationService {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    private final ProjectAccessApplicationService projectAccess;
    private final ProjectChangeRepository repository;
    private final ProjectChangeCursorCodec cursorCodec;
    private final Clock clock;

    public ProjectChangeApplicationService(
        ProjectAccessApplicationService projectAccess,
        ProjectChangeRepository repository,
        ProjectChangeCursorCodec cursorCodec,
        Clock clock
    ) {
        this.projectAccess = projectAccess;
        this.repository = repository;
        this.cursorCodec = cursorCodec;
        this.clock = clock;
    }

    public ProjectChangesDto poll(
        Long userId,
        Long projectId,
        String afterCursor,
        int requestedLimit
    ) {
        projectAccess.requireAccessibleProject(userId, projectId);
        if (afterCursor == null || afterCursor.isBlank()) {
            return baseline(projectId, false);
        }
        Optional<ProjectChangeCursorCodec.DecodedCursor> decodedCursor =
            cursorCodec.decode(projectId, afterCursor);
        if (decodedCursor.isEmpty()) {
            return baseline(projectId, true);
        }
        ProjectChangeCursorCodec.DecodedCursor decoded = decodedCursor.get();
        if (decoded.expired()) {
            return baseline(projectId, true);
        }
        long purgedThroughEventId = repository.purgedThroughEventId(projectId);
        if (purgedThroughEventId > 0 && decoded.eventId() <= purgedThroughEventId) {
            return baseline(projectId, true);
        }

        int limit = normalizedLimit(requestedLimit);
        List<RawProjectEvent> fetched = repository.findAfter(
            projectId,
            decoded.eventId(),
            limit + 1
        );
        boolean hasMore = fetched.size() > limit;
        List<RawProjectEvent> scanned = hasMore
            ? fetched.subList(0, limit)
            : fetched;
        long nextEventId = scanned.isEmpty()
            ? decoded.eventId()
            : scanned.getLast().id();
        List<ProjectChangeDto> items = new ArrayList<>();
        for (RawProjectEvent event : scanned) {
            toSafeChange(event).ifPresent(items::add);
        }
        return new ProjectChangesDto(
            List.copyOf(items),
            cursorCodec.issue(projectId, nextEventId),
            clock.instant().plus(ProjectChangeCursorCodec.CURSOR_TTL),
            hasMore,
            false
        );
    }

    public void recordCommandChange(
        Long userId,
        Long projectId,
        String resourceType,
        Long resourceId,
        String actionCode,
        String idempotencyKey
    ) {
        projectAccess.requireAccessibleProject(userId, projectId);
        String normalizedType = normalized(resourceType);
        if ((!"FILE".equals(normalizedType) && !"DIRECTORY".equals(normalizedType))
            || resourceId == null || resourceId <= 0
            || actionCode == null || actionCode.isBlank()
            || idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw new IllegalArgumentException("invalid project change command event");
        }
        repository.appendCommandEvent(
            projectId,
            normalizedType,
            "FILE".equals(normalizedType) ? "FILE_RESOURCE" : "LOGICAL_DIRECTORY",
            String.valueOf(resourceId),
            actionCode.trim().toLowerCase(Locale.ROOT),
            userId,
            idempotencyKey
        );
    }

    private Optional<ProjectChangeDto> toSafeChange(RawProjectEvent event) {
        String eventType = normalized(event.eventType());
        String aggregateType = normalized(event.aggregateType());
        String action = normalized(event.actionCode());
        ProjectChangeEventType mappedEvent;
        ProjectChangeResourceType resourceType;

        if (isFileAvailableAction(action)) {
            mappedEvent = ProjectChangeEventType.FILE_AVAILABLE;
            resourceType = ProjectChangeResourceType.FILE;
        } else if (isDirectoryEvent(eventType, aggregateType, action)) {
            mappedEvent = ProjectChangeEventType.DIRECTORY_CHANGED;
            resourceType = ProjectChangeResourceType.DIRECTORY;
        } else if (isPermissionEvent(eventType, aggregateType, action)) {
            mappedEvent = ProjectChangeEventType.PERMISSION_CHANGED;
            resourceType = ProjectChangeResourceType.MEMBERSHIP;
        } else if (isModelEvent(eventType, aggregateType, action)) {
            mappedEvent = ProjectChangeEventType.MODEL_STATE_CHANGED;
            resourceType = ProjectChangeResourceType.MODEL;
        } else if (isFileEvent(eventType, aggregateType, action)) {
            mappedEvent = isRemovalAction(action)
                ? ProjectChangeEventType.FILE_REMOVED
                : ProjectChangeEventType.FILE_UPDATED;
            resourceType = ProjectChangeResourceType.FILE;
        } else {
            return Optional.empty();
        }

        return Optional.of(new ProjectChangeDto(
            cursorCodec.issue(event.projectId(), event.id()),
            String.valueOf(event.id()),
            mappedEvent,
            event.projectId(),
            resourceType,
            safeResourceId(event),
            event.occurredAt()
        ));
    }

    private boolean isFileEvent(
        String eventType,
        String aggregateType,
        String action
    ) {
        return "FILE".equals(eventType)
            || "FILE_RESOURCE".equals(aggregateType)
            || action.startsWith("ASSET.FILE.")
            || action.startsWith("FILE.")
            || action.startsWith("NAS.FILE.");
    }

    private boolean isDirectoryEvent(
        String eventType,
        String aggregateType,
        String action
    ) {
        return "DIRECTORY".equals(eventType)
            || aggregateType.contains("DIRECTORY")
            || action.startsWith("DIRECTORY.")
            || action.startsWith("NAS.DIRECTORY.");
    }

    private boolean isPermissionEvent(
        String eventType,
        String aggregateType,
        String action
    ) {
        return "MEMBERSHIP".equals(eventType)
            || aggregateType.contains("MEMBER")
            || aggregateType.contains("ROLE")
            || action.startsWith("PROJECT.MEMBER.")
            || action.startsWith("PROJECT.ROLE.")
            || action.startsWith("PROJECT.PERMISSION.");
    }

    private boolean isModelEvent(
        String eventType,
        String aggregateType,
        String action
    ) {
        return "MODEL".equals(eventType)
            || aggregateType.contains("MODEL")
            || aggregateType.contains("LIGHTWEIGHT")
            || action.startsWith("MODEL.")
            || action.startsWith("LIGHTWEIGHT.");
    }

    private boolean isRemovalAction(String action) {
        return action.endsWith(".REMOVED")
            || action.endsWith(".REMOVE")
            || action.endsWith(".DELETED")
            || action.endsWith(".DELETE")
            || action.endsWith(".ARCHIVED")
            || action.endsWith(".ARCHIVE")
            || action.endsWith(".QUARANTINED")
            || action.endsWith(".QUARANTINE");
    }

    private boolean isFileAvailableAction(String action) {
        return "FIELD_UPLOAD.AVAILABLE".equals(action)
            || "FILE.AVAILABLE".equals(action);
    }

    private String safeResourceId(RawProjectEvent event) {
        String aggregateId = event.aggregateId();
        if (aggregateId != null && aggregateId.matches("[A-Za-z0-9_-]{1,128}")) {
            return aggregateId;
        }
        return "event-" + event.id();
    }

    private String normalized(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private int normalizedLimit(int requestedLimit) {
        if (requestedLimit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(requestedLimit, MAX_LIMIT);
    }

    private ProjectChangesDto baseline(
        Long projectId,
        boolean requiresFullRefresh
    ) {
        long latestEventId = repository.latestEventId(projectId);
        return new ProjectChangesDto(
            List.of(),
            cursorCodec.issue(projectId, latestEventId),
            cursorCodec.expiresAt(),
            false,
            requiresFullRefresh
        );
    }
}
