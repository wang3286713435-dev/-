package com.zhuoyu.delivery.collaboration.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectAuditService {

    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();

    private final ProjectAuditRepository repository;

    public ProjectAuditService(ProjectAuditRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Long projectId, Long actorUserId, Action action, Target target, Long targetId) {
        requireUserActor(actorUserId);
        repository.append(new ProjectAuditRepository.ProjectAuditEvent(
            projectId,
            actorUserId,
            action.code,
            target.name(),
            targetId
        ));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(
        Long projectId,
        Long actorUserId,
        Action action,
        Target target,
        Long targetId,
        ChangeDetails details
    ) {
        details = Objects.requireNonNull(details, "details");
        if (actorUserId == null && !details.source().startsWith("SYSTEM_")) {
            throw new IllegalArgumentException("actorUserId must be positive for user audit");
        }
        if (actorUserId != null) {
            requireUserActor(actorUserId);
        }
        repository.append(new ProjectAuditRepository.ProjectAuditEvent(
            projectId,
            actorUserId,
            action.code,
            target.name(),
            targetId,
            serialize(details)
        ));
    }

    private static void requireUserActor(Long actorUserId) {
        if (actorUserId == null || actorUserId <= 0) {
            throw new IllegalArgumentException("actorUserId must be positive for user audit");
        }
    }

    private static String serialize(ChangeDetails details) {
        try {
            return AUDIT_JSON.writeValueAsString(details);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("项目审计详情无法序列化", exception);
        }
    }

    public record ChangeDetails(
        Map<String, Object> before,
        Map<String, Object> after,
        String reason,
        String source
    ) {
        private static final Set<String> SENSITIVE_FIELD_FRAGMENTS = Set.of(
            "token",
            "password",
            "phone",
            "cookie",
            "ticket",
            "handle",
            "secret"
        );
        private static final Pattern FULL_PHONE_NUMBER = Pattern.compile(
            "(?<!\\d)(?:\\+?86[ -]?)?1[3-9](?:[ -]?\\d){9}(?!\\d)"
        );

        public ChangeDetails {
            before = immutableStateSnapshot(before, "before");
            after = immutableStateSnapshot(after, "after");
            reason = normalizeOptional(reason);
            source = requireText(source, "source");
            rejectSensitiveFields(before);
            rejectSensitiveFields(after);
            rejectSensitiveFields(reason);
            rejectSensitiveFields(source);
        }

        private static Map<String, Object> immutableStateSnapshot(
            Map<String, Object> state,
            String field
        ) {
            Objects.requireNonNull(state, field);
            var snapshot = new LinkedHashMap<String, Object>();
            state.forEach((key, value) -> {
                String normalizedKey = requireText(key, field + " key");
                snapshot.put(normalizedKey, immutableValue(value));
            });
            return Collections.unmodifiableMap(snapshot);
        }

        private static Object immutableValue(Object value) {
            if (value instanceof Map<?, ?> map) {
                var snapshot = new LinkedHashMap<String, Object>();
                map.forEach((key, nestedValue) -> {
                    if (!(key instanceof String stringKey)) {
                        throw new IllegalArgumentException("audit state keys must be strings");
                    }
                    snapshot.put(requireText(stringKey, "audit state key"), immutableValue(nestedValue));
                });
                return Collections.unmodifiableMap(snapshot);
            }
            if (value instanceof Iterable<?> values) {
                var snapshot = new ArrayList<>();
                values.forEach(nestedValue -> snapshot.add(immutableValue(nestedValue)));
                return Collections.unmodifiableList(snapshot);
            }
            return value;
        }

        private static void rejectSensitiveFields(Object value) {
            if (value instanceof Map<?, ?> map) {
                map.forEach((key, nestedValue) -> {
                    String field = Objects.toString(key, "");
                    String normalized = field.replaceAll("[^A-Za-z0-9]", "")
                        .toLowerCase(Locale.ROOT);
                    if (SENSITIVE_FIELD_FRAGMENTS.stream().anyMatch(normalized::contains)) {
                        throw new IllegalArgumentException("sensitive audit field is forbidden: " + field);
                    }
                    rejectSensitiveFields(nestedValue);
                });
                return;
            }
            if (value instanceof Iterable<?> values) {
                values.forEach(ChangeDetails::rejectSensitiveFields);
                return;
            }
            if (value instanceof String text && FULL_PHONE_NUMBER.matcher(text).find()) {
                throw new IllegalArgumentException("full phone number is forbidden in audit details");
            }
        }

        private static String normalizeOptional(String value) {
            if (value == null) {
                return null;
            }
            String normalized = value.trim();
            return normalized.isEmpty() ? null : normalized;
        }

        private static String requireText(String value, String field) {
            Objects.requireNonNull(value, field);
            String normalized = value.trim();
            if (normalized.isEmpty()) {
                throw new IllegalArgumentException(field + " must not be blank");
            }
            return normalized;
        }
    }

    public enum Action {
        WEB_INVITATION_CREATE("collaboration.web-invitation.create"),
        WEB_INVITATION_ACTIVATE("collaboration.web-invitation.activate"),
        WEB_INVITATION_REVOKE("collaboration.web-invitation.revoke"),
        MEMBER_UNIT_UPDATE("collaboration.team.member-unit.update"),
        MEMBER_ROLES_REPLACE("collaboration.team.member-roles.replace"),
        CUSTOM_ROLE_CREATE("collaboration.team.custom-role.create"),
        CUSTOM_ROLE_UPDATE("collaboration.team.custom-role.update"),
        CUSTOM_ROLE_DISABLE("collaboration.team.custom-role.disable"),
        PROJECT_UNIT_CREATE("collaboration.team.project-unit.create"),
        PROJECT_UNIT_UPDATE("collaboration.team.project-unit.update"),
        PROJECT_UNIT_DISABLE("collaboration.team.project-unit.disable"),
        MEMBER_DISABLE("collaboration.team.member.disable"),
        ASSET_ACCESS_SESSION_CREATE("collaboration.asset-access.session.create"),
        ASSET_ACCESS_OPEN("collaboration.asset-access.open"),
        VIEWER_SESSION_CREATE("collaboration.viewer.session.create"),
        MODEL_CREATE("collaboration.model.create"),
        MODEL_VERSION_FINALIZE("collaboration.model.version.finalize"),
        MODEL_REVISION_NOTE("collaboration.model.revision.note"),
        MODEL_REVISION_RETRY("collaboration.model.revision.retry"),
        MODEL_NODE_MOVE("collaboration.model.node.move"),
        MODEL_ARCHIVE("collaboration.model.archive"),
        MODEL_RESTORE("collaboration.model.restore");

        private final String code;

        Action(String code) {
            this.code = code;
        }
    }

    public enum Target {
        WEB_INVITATION,
        PROJECT_MEMBER,
        PROJECT_ROLE,
        PROJECT_UNIT,
        FILE_RESOURCE,
        MODEL_JOB,
        MODEL_INTEGRATION,
        FILE_REVISION
    }
}
