package com.zhuoyu.delivery.collaboration.audit;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public interface ProjectAuditRepository {

    void append(ProjectAuditEvent event);

    List<ProjectAuditRow> listBefore(Long projectId, long beforeId, int limit);

    record ProjectAuditRow(
        Long id,
        Long projectId,
        Long actorUserId,
        String actionCode,
        String targetType,
        String targetId,
        String traceId,
        String detailsJson,
        Instant createdAt
    ) {
    }

    record ProjectAuditEvent(
        Long projectId,
        Long actorUserId,
        String actionCode,
        String targetType,
        String targetId,
        String traceId,
        String detailsJson
    ) {
        public ProjectAuditEvent(
            Long projectId,
            Long actorUserId,
            String actionCode,
            String targetType,
            Long targetId
        ) {
            this(
                projectId,
                actorUserId,
                actionCode,
                targetType,
                numericTargetId(targetId),
                null,
                null
            );
        }

        public ProjectAuditEvent(
            Long projectId,
            Long actorUserId,
            String actionCode,
            String targetType,
            Long targetId,
            String detailsJson
        ) {
            this(
                projectId,
                actorUserId,
                actionCode,
                targetType,
                numericTargetId(targetId),
                null,
                detailsJson
            );
        }

        public ProjectAuditEvent {
            requirePositive(projectId, "projectId");
            requireOptionalPositive(actorUserId, "actorUserId");
            actionCode = requireCode(actionCode, 128, "actionCode");
            targetType = requireCode(targetType, 64, "targetType");
            targetId = requireCode(targetId, 128, "targetId");
            traceId = normalizeOptionalCode(traceId, 64, "traceId");
            if (detailsJson != null && detailsJson.isBlank()) {
                throw new IllegalArgumentException("detailsJson must not be blank when present");
            }
        }

        private static void requireOptionalPositive(Long value, String field) {
            if (value != null && value <= 0) {
                throw new IllegalArgumentException(field + " must be positive when present");
            }
        }

        private static void requirePositive(Long value, String field) {
            if (value == null || value <= 0) {
                throw new IllegalArgumentException(field + " must be positive");
            }
        }

        private static String numericTargetId(Long value) {
            requirePositive(value, "targetId");
            return String.valueOf(value);
        }

        private static String requireCode(String value, int maxLength, String field) {
            Objects.requireNonNull(value, field);
            String normalized = value.trim();
            if (normalized.isEmpty() || normalized.length() > maxLength) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return normalized;
        }

        private static String normalizeOptionalCode(
            String value,
            int maxLength,
            String field
        ) {
            if (value == null) {
                return null;
            }
            return requireCode(value, maxLength, field);
        }
    }
}
