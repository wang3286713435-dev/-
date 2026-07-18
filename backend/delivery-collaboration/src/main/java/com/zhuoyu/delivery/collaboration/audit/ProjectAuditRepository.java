package com.zhuoyu.delivery.collaboration.audit;

import java.util.Objects;

public interface ProjectAuditRepository {

    void append(ProjectAuditEvent event);

    record ProjectAuditEvent(
        Long projectId,
        Long actorUserId,
        String actionCode,
        String targetType,
        Long targetId,
        String detailsJson
    ) {
        public ProjectAuditEvent(
            Long projectId,
            Long actorUserId,
            String actionCode,
            String targetType,
            Long targetId
        ) {
            this(projectId, actorUserId, actionCode, targetType, targetId, null);
        }

        public ProjectAuditEvent {
            requirePositive(projectId, "projectId");
            requireOptionalPositive(actorUserId, "actorUserId");
            requirePositive(targetId, "targetId");
            actionCode = requireCode(actionCode, 128, "actionCode");
            targetType = requireCode(targetType, 64, "targetType");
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

        private static String requireCode(String value, int maxLength, String field) {
            Objects.requireNonNull(value, field);
            String normalized = value.trim();
            if (normalized.isEmpty() || normalized.length() > maxLength) {
                throw new IllegalArgumentException(field + " is invalid");
            }
            return normalized;
        }
    }
}
