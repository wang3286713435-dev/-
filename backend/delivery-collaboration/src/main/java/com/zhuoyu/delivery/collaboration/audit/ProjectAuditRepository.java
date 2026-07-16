package com.zhuoyu.delivery.collaboration.audit;

import java.util.Objects;

public interface ProjectAuditRepository {

    void append(ProjectAuditEvent event);

    record ProjectAuditEvent(
        Long projectId,
        Long actorUserId,
        String actionCode,
        String targetType,
        Long targetId
    ) {
        public ProjectAuditEvent {
            requirePositive(projectId, "projectId");
            requirePositive(actorUserId, "actorUserId");
            requirePositive(targetId, "targetId");
            actionCode = requireCode(actionCode, 128, "actionCode");
            targetType = requireCode(targetType, 64, "targetType");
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
