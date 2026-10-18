package com.zhuoyu.delivery.visualization.bimlw.automation;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class BimLwAutomationPolicyRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public BimLwAutomationPolicyRepository(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PolicySnapshot read(long projectId) {
        requireProject(projectId);
        GlobalPolicy global = global(false);
        ProjectPolicy project = project(projectId, false);
        return snapshot(global, project);
    }

    public PolicySnapshot readGlobal() {
        return snapshot(global(false), new ProjectPolicy(false, false, 0L, null));
    }

    public PolicySnapshot updateGlobal(UpdateCommand command) {
        requireCommand(command, false);
        return requireResult(transactions.execute(status -> {
            GlobalPolicy before = global(true);
            Decision existing = decision(command.idempotencyKey());
            if (existing != null) {
                requireSameDecision(existing, "GLOBAL", null, command);
                return snapshot(
                    before,
                    new ProjectPolicy(false, false, 0L, null)
                );
            }
            requireVersion(before.rowVersion(), command.expectedRowVersion());
            int changed = jdbc.update("""
                UPDATE visualization_bim_lw_global_automation_policy
                SET enabled = :enabled,
                    row_version = row_version + 1,
                    updated_by_user_id = :actor
                WHERE singleton_id = 1 AND row_version = :expected
                """, parameters(command));
            if (changed != 1) throw conflict();
            insertDecision("GLOBAL", null, before.enabled(), command);
            return readGlobal();
        }));
    }

    public PolicySnapshot updateProject(UpdateCommand command) {
        requireCommand(command, true);
        return requireResult(transactions.execute(status -> {
            GlobalPolicy global = global(true);
            ProjectPolicy before = project(command.projectId(), true);
            Decision existing = decision(command.idempotencyKey());
            if (existing != null) {
                requireSameDecision(existing, "PROJECT", command.projectId(), command);
                return snapshot(global, before);
            }
            requireVersion(before.rowVersion(), command.expectedRowVersion());
            if (before.present()) {
                int changed = jdbc.update("""
                    UPDATE visualization_bim_lw_project_automation_policies
                    SET enabled = :enabled,
                        row_version = row_version + 1,
                        updated_by_user_id = :actor
                    WHERE project_id = :projectId AND row_version = :expected
                    """, parameters(command));
                if (changed != 1) throw conflict();
            } else {
                try {
                    jdbc.update("""
                        INSERT INTO visualization_bim_lw_project_automation_policies (
                            project_id, enabled, row_version, updated_by_user_id
                        ) VALUES (:projectId, :enabled, 1, :actor)
                        """, parameters(command));
                } catch (DuplicateKeyException concurrent) {
                    throw conflict();
                }
            }
            insertDecision("PROJECT", command.projectId(), before.enabled(), command);
            return read(command.projectId());
        }));
    }

    public boolean autoClaimAllowed(long projectId) {
        PolicySnapshot snapshot = read(projectId);
        return snapshot.globalEnabled() && snapshot.projectEnabled();
    }

    private void insertDecision(
        String scope,
        Long projectId,
        boolean previous,
        UpdateCommand command
    ) {
        long resultingVersion = command.expectedRowVersion() + 1L;
        try {
            jdbc.update("""
                INSERT INTO visualization_bim_lw_automation_policy_decisions (
                    event_id, idempotency_key, scope_type, project_id,
                    previous_enabled, resulting_enabled,
                    expected_row_version, resulting_row_version,
                    actor_user_id, reason
                ) VALUES (
                    :eventId, :idempotencyKey, :scope, :projectId,
                    :previous, :enabled, :expected, :resulting,
                    :actor, :reason
                )
                """, new MapSqlParameterSource()
                .addValue("eventId", UUID.randomUUID().toString())
                .addValue("idempotencyKey", command.idempotencyKey())
                .addValue("scope", scope)
                .addValue("projectId", projectId)
                .addValue("previous", previous)
                .addValue("enabled", command.enabled())
                .addValue("expected", command.expectedRowVersion())
                .addValue("resulting", resultingVersion)
                .addValue("actor", command.actorUserId())
                .addValue("reason", command.reason()));
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
    }

    private Decision decision(String key) {
        List<Decision> rows = jdbc.query("""
            SELECT scope_type, project_id, resulting_enabled,
                   expected_row_version, actor_user_id, reason
            FROM visualization_bim_lw_automation_policy_decisions
            WHERE idempotency_key = :key
            """, Map.of("key", key), (row, ignored) -> new Decision(
                row.getString("scope_type"),
                nullableLong(row.getObject("project_id")),
                row.getBoolean("resulting_enabled"),
                row.getLong("expected_row_version"),
                row.getLong("actor_user_id"),
                row.getString("reason")
            ));
        if (rows.size() > 1) {
            throw new IllegalStateException("multiple BIM-LW policy decisions");
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static void requireSameDecision(
        Decision existing,
        String scope,
        Long projectId,
        UpdateCommand command
    ) {
        if (!scope.equals(existing.scope())
            || !Objects.equals(projectId, existing.projectId())
            || existing.enabled() != command.enabled()
            || existing.expectedRowVersion() != command.expectedRowVersion()
            || existing.actorUserId() != command.actorUserId()
            || !Objects.equals(existing.reason(), command.reason())) {
            throw new BusinessException(
                "BIM_LW_AUTOMATION_IDEMPOTENCY_CONFLICT",
                "同一幂等键对应了不同的自动轻量化设置",
                HttpStatus.CONFLICT
            );
        }
    }

    private GlobalPolicy global(boolean lock) {
        String sql = """
            SELECT enabled, row_version, updated_at
            FROM visualization_bim_lw_global_automation_policy
            WHERE singleton_id = 1
            """ + (lock ? " FOR UPDATE" : "");
        return jdbc.queryForObject(sql, Map.of(), (row, ignored) -> new GlobalPolicy(
            row.getBoolean("enabled"), row.getLong("row_version"),
            row.getTimestamp("updated_at").toInstant()
        ));
    }

    private ProjectPolicy project(long projectId, boolean lock) {
        String sql = """
            SELECT enabled, row_version, updated_at
            FROM visualization_bim_lw_project_automation_policies
            WHERE project_id = :projectId
            """ + (lock ? " FOR UPDATE" : "");
        List<ProjectPolicy> rows = jdbc.query(sql, Map.of("projectId", projectId),
            (row, ignored) -> new ProjectPolicy(
                true, row.getBoolean("enabled"), row.getLong("row_version"),
                row.getTimestamp("updated_at").toInstant()
            ));
        if (rows.size() > 1) throw new IllegalStateException("multiple project policies");
        return rows.isEmpty()
            ? new ProjectPolicy(false, false, 0L, null)
            : rows.getFirst();
    }

    private static PolicySnapshot snapshot(GlobalPolicy global, ProjectPolicy project) {
        return new PolicySnapshot(
            global.enabled(), project.enabled(), global.rowVersion(),
            project.rowVersion(), global.updatedAt(), project.updatedAt()
        );
    }

    private static MapSqlParameterSource parameters(UpdateCommand command) {
        return new MapSqlParameterSource()
            .addValue("projectId", command.projectId())
            .addValue("enabled", command.enabled())
            .addValue("actor", command.actorUserId())
            .addValue("expected", command.expectedRowVersion());
    }

    private static void requireCommand(UpdateCommand command, boolean projectRequired) {
        Objects.requireNonNull(command, "command");
        if (command.actorUserId() <= 0L || command.expectedRowVersion() < 0L
            || (projectRequired && command.projectId() <= 0L)
            || command.idempotencyKey() == null
            || !command.idempotencyKey().matches("[0-9a-f]{64}")
            || command.reason() == null || command.reason().isBlank()
            || command.reason().length() > 512) {
            throw new IllegalArgumentException("BIM-LW policy command is invalid");
        }
    }

    private static void requireProject(long projectId) {
        if (projectId <= 0L) throw new IllegalArgumentException("projectId is invalid");
    }

    private static void requireVersion(long actual, long expected) {
        if (actual != expected) throw conflict();
    }

    private static BusinessException conflict() {
        return new BusinessException(
            "BIM_LW_AUTOMATION_POLICY_CONFLICT",
            "自动轻量化设置已被其他操作更新，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    private static PolicySnapshot requireResult(PolicySnapshot result) {
        if (result == null) throw new IllegalStateException("policy transaction failed");
        return result;
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private record GlobalPolicy(boolean enabled, long rowVersion, Instant updatedAt) { }
    private record ProjectPolicy(
        boolean present, boolean enabled, long rowVersion, Instant updatedAt
    ) { }
    private record Decision(
        String scope,
        Long projectId,
        boolean enabled,
        long expectedRowVersion,
        long actorUserId,
        String reason
    ) { }

    public record PolicySnapshot(
        boolean globalEnabled,
        boolean projectEnabled,
        long globalRowVersion,
        long projectRowVersion,
        Instant globalUpdatedAt,
        Instant projectUpdatedAt
    ) { }

    public record UpdateCommand(
        long actorUserId,
        long projectId,
        boolean enabled,
        long expectedRowVersion,
        String idempotencyKey,
        String reason
    ) { }
}
