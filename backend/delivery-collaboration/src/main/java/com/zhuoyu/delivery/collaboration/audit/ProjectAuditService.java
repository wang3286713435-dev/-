package com.zhuoyu.delivery.collaboration.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;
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

    /** Missing/old/ambiguous provenance never authorizes replacing an existing member's roles. */
    public boolean provesUntouchedAutomaticObserver(Long projectId,Long memberId,List<String> coreRoleCodes) {
        if(projectId==null || projectId<=0 || memberId==null || memberId<=0 || coreRoleCodes==null || coreRoleCodes.isEmpty())return false;
        var current=new java.util.LinkedHashSet<>(coreRoleCodes);
        if(current.stream().anyMatch(role->role==null || role.isBlank() || !role.equals(role.trim())))return false;
        var rows=repository.listBefore(projectId,Long.MAX_VALUE,256);
        if(rows==null || rows.size()>256)return false;
        for(var row:rows) {
            if(!projectId.equals(row.projectId()))return false;
            if(!"PROJECT_MEMBER".equals(row.targetType()) || !memberId.toString().equals(row.targetId()))continue;
            if(row.actorUserId()!=null || !Action.MEMBER_ROLES_REPLACE.code.equals(row.actionCode())
                || row.detailsJson()==null || row.detailsJson().length()>16384)return false;
            try {
                var details=AUDIT_JSON.readTree(row.detailsJson());
                if(!"UNKNOWN_CORE_ROLE".equals(details.path("reason").asText())
                    || !"SYSTEM_RECONCILIATION".equals(details.path("source").asText())
                    || !"OBSERVER".equals(details.path("after").path("mappedRole").asText()))return false;
                var original=details.path("before").path("coreRoleCodes");
                var unknown=details.path("after").path("unknownRoleCodes");
                if(!original.isArray() || !unknown.isArray() || unknown.isEmpty())return false;
                var recorded=new java.util.LinkedHashSet<String>();
                for(var role:original) {if(!role.isTextual())return false;recorded.add(role.textValue());}
                for(var role:unknown)if(!role.isTextual() || !recorded.contains(role.textValue()))return false;
                return current.equals(recorded);
            } catch(JsonProcessingException malformed) {return false;}
        }
        return false;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Long projectId, Long actorUserId, Action action, Target target, Long targetId) {
        requireUserActor(actorUserId);
        repository.append(event(projectId, actorUserId, action, target, targetId, null));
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
        repository.append(event(
            projectId,
            actorUserId,
            action,
            target,
            targetId,
            serialize(details)
        ));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordOpaque(
        Long projectId,
        Long actorUserId,
        Action action,
        Target target,
        String targetId,
        ChangeDetails details
    ) {
        details = Objects.requireNonNull(details, "details");
        requireUserActor(actorUserId);
        repository.append(event(
            projectId,
            actorUserId,
            action,
            target,
            targetId,
            serialize(details)
        ));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependent(
        Long projectId,
        Long actorUserId,
        Action action,
        Target target,
        Long targetId,
        ChangeDetails details
    ) {
        details = Objects.requireNonNull(details, "details");
        requireUserActor(actorUserId);
        repository.append(event(
            projectId,
            actorUserId,
            action,
            target,
            targetId,
            serialize(details)
        ));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependentOpaque(
        Long projectId,
        Long actorUserId,
        Action action,
        Target target,
        String targetId,
        ChangeDetails details
    ) {
        details = Objects.requireNonNull(details, "details");
        requireUserActor(actorUserId);
        repository.append(event(
            projectId,
            actorUserId,
            action,
            target,
            targetId,
            serialize(details)
        ));
    }

    private static ProjectAuditRepository.ProjectAuditEvent event(
        Long projectId,
        Long actorUserId,
        Action action,
        Target target,
        Long targetId,
        String detailsJson
    ) {
        if (targetId == null || targetId <= 0) {
            throw new IllegalArgumentException("targetId must be positive");
        }
        return event(
            projectId,
            actorUserId,
            action,
            target,
            String.valueOf(targetId),
            detailsJson
        );
    }

    private static ProjectAuditRepository.ProjectAuditEvent event(
        Long projectId,
        Long actorUserId,
        Action action,
        Target target,
        String targetId,
        String detailsJson
    ) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(targetId, "targetId");
        return new ProjectAuditRepository.ProjectAuditEvent(
            projectId,
            actorUserId,
            action.code,
            target.name(),
            targetId,
            TraceIdHolder.getTraceId(),
            detailsJson
        );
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
            "csrf",
            "ticket",
            "handle",
            "secret"
        );
        private static final Pattern FULL_PHONE_NUMBER = Pattern.compile(
            "(?<!\\d)(?:\\+?86[ -]?)?1[3-9](?:[ -]?\\d){9}(?!\\d)"
        );
        private static final Map<String, Pattern> PHONE_SAFE_OPAQUE_FIELDS = Map.of(
            "conversationPublicId", Pattern.compile("cnv_[0-9a-f]{32}"),
            "messagePublicId", Pattern.compile("msg_[0-9a-f]{32}")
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
                    if (!isPhoneSafeOpaqueValue(field, nestedValue)) {
                        rejectSensitiveFields(nestedValue);
                    }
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

        private static boolean isPhoneSafeOpaqueValue(String field, Object value) {
            if (!(value instanceof String text)) {
                return false;
            }
            Pattern allowedFormat = PHONE_SAFE_OPAQUE_FIELDS.get(field);
            return allowedFormat != null && allowedFormat.matcher(text).matches();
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
        MODEL_RESTORE("collaboration.model.restore"),
        MESSAGE_SEND("collaboration.message.send");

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
        FILE_REVISION,
        COLLABORATION_MESSAGE,
        COLLABORATION_CONVERSATION
    }
}
