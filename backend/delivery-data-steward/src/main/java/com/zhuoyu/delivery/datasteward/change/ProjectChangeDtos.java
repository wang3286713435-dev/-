package com.zhuoyu.delivery.datasteward.change;

import java.time.Instant;
import java.util.List;

public final class ProjectChangeDtos {

    private ProjectChangeDtos() {
    }

    public enum ProjectChangeEventType {
        FILE_AVAILABLE,
        FILE_UPDATED,
        FILE_REMOVED,
        DIRECTORY_CHANGED,
        PERMISSION_CHANGED,
        MODEL_STATE_CHANGED
    }

    public enum ProjectChangeResourceType {
        FILE,
        DIRECTORY,
        MEMBERSHIP,
        MODEL
    }

    public record ProjectChangeDto(
        String cursor,
        String eventId,
        ProjectChangeEventType eventType,
        Long projectId,
        ProjectChangeResourceType resourceType,
        String resourceId,
        Instant occurredAt
    ) {
    }

    public record ProjectChangesDto(
        List<ProjectChangeDto> items,
        String nextCursor,
        Instant cursorExpiresAt,
        boolean hasMore,
        boolean requiresFullRefresh
    ) {
    }
}
