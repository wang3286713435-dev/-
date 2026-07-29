package com.zhuoyu.delivery.collaboration.audit;

import java.time.Instant;
import java.util.List;

public final class ProjectAuditDtos {

    private ProjectAuditDtos() {
    }

    public record AuditTarget(String type, String id) {
    }

    public record AuditEvent(
        String traceId,
        String actor,
        String action,
        String result,
        AuditTarget target,
        Instant occurredAt
    ) {
    }

    public record AuditEventPage(
        Long projectId,
        List<AuditEvent> items,
        String nextCursor,
        boolean hasMore
    ) {
    }
}
