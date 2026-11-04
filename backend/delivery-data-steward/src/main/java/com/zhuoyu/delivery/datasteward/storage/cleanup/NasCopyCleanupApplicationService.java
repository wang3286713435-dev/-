package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** The only public composition boundary; physical tuples remain in package-private collaborators. */
@Service
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(prefix = "delivery.storage.nas-copy-cleanup", name = "enabled", havingValue = "true")
public class NasCopyCleanupApplicationService {
    private final NamedParameterJdbcTemplate jdbc;
    private final NasCopyCleanupProperties properties;
    private final SystemRoleApplicationService roles;
    private final ProjectAccessApplicationService projects;
    private final AuthorizationMutationLockService locks;
    private final NasGenerationContentSafetyVerifier verifier;
    private final NasCopyCleanupObjectPort objects;
    private final AuditLogApplicationService audit;
    private final Clock clock;
    private final FileWorkGate gate;

    @Autowired
    public NasCopyCleanupApplicationService(NamedParameterJdbcTemplate jdbc, NasCopyCleanupProperties properties,
        SystemRoleApplicationService roles, ProjectAccessApplicationService projects, AuthorizationMutationLockService locks,
        NasGenerationContentSafetyVerifier verifier, NasCopyCleanupObjectPort objects, AuditLogApplicationService audit,
        FileWorkGate gate) {
        this(jdbc, properties, roles, projects, locks, verifier, objects, audit, Clock.systemUTC(), gate);
    }

    public NasCopyCleanupApplicationService(NamedParameterJdbcTemplate jdbc, NasCopyCleanupProperties properties,
        SystemRoleApplicationService roles, ProjectAccessApplicationService projects, AuthorizationMutationLockService locks,
        NasGenerationContentSafetyVerifier verifier, NasCopyCleanupObjectPort objects, AuditLogApplicationService audit,
        Clock clock, FileWorkGate gate) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.properties = Objects.requireNonNull(properties);
        this.roles = Objects.requireNonNull(roles);
        this.projects = Objects.requireNonNull(projects);
        this.locks = Objects.requireNonNull(locks);
        this.verifier = Objects.requireNonNull(verifier);
        this.objects = Objects.requireNonNull(objects);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        this.gate = Objects.requireNonNull(gate);
    }

    public PlanResult prepare(long actor, NasCopyCleanupDtos.PlanRequest request, String idempotencyKey) {
        try (var operation = gate.open(FileWorkGate.Kind.CLEANUP)) {
            requireAdministrator(actor);
            NasCopyCleanupPolicy.require(request != null && request.projectId() != null
                && request.maxDeleteBytes() != null, "NAS_COPY_PLAN_CREATE_INVALID");
            long project = request.projectId();
            var preparation = NasCopyCleanupPlanPreparation.fromSharedJdbc(jdbc, properties, roles, projects, locks,
                verifier, objects, receipt -> audit.record(project, "data-steward", "storage.copy.cleanup.plan.create",
                    "NAS_COPY_CLEANUP_PLAN", receipt.planHandle(), actor,
                    Map.of("manifestSha256", receipt.manifestDigest(), "itemCount", receipt.itemCount(),
                        "readyBytes", receipt.totalBytes(), "status", receipt.status())), clock);
            var result = preparation.prepare(actor, project, keyDigest(idempotencyKey), request.cutoffAt(),
                request.maxDeleteBytes(), request.storageObjectIds());
            if (result.summary() == null) return new PlanResult(result.planHandle(), "RELOAD_REQUIRED", null, List.of());
            try {
                new NasCopyCleanupAccess(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()),
                    properties, roles, projects, locks).requireRead(project, actor);
                var items = new JdbcNasCopyCleanupPlanReader(jdbc, clock).items(project, result.planHandle(), null, 100)
                    .stream().map(item -> new NasCopyCleanupDtos.PlanItem(item.itemHandle(), item.sequence(), item.status(),
                        item.reasonCode(), item.sizeBytes(), item.rowVersion())).toList();
                return new PlanResult(result.planHandle(), result.outcome().name(), summary(result.summary()), items);
            } catch (RuntimeException readBackFailure) {
                // Creation may have committed. Do not retry creation or claim a rollback here.
                return new PlanResult(result.planHandle(), "RELOAD_REQUIRED", null, List.of());
            }
        }
    }

    public PlanResult get(long actor, String planHandle, Long afterSequence, int limit) {
        try (var operation = gate.open(FileWorkGate.Kind.CLEANUP)) {
            requireAdministrator(actor);
            long project = projectOf(planHandle);
            new NasCopyCleanupAccess(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()),
                properties, roles, projects, locks).requireRead(project, actor);
            var reader = new JdbcNasCopyCleanupPlanReader(jdbc, clock);
            var summary = reader.summary(project, planHandle);
            var items = reader.items(project, planHandle, afterSequence, limit).stream()
                .map(item -> new NasCopyCleanupDtos.PlanItem(item.itemHandle(), item.sequence(), item.status(),
                    item.reasonCode(), item.sizeBytes(), item.rowVersion())).toList();
            return new PlanResult(planHandle, "READ_BACK_CONFIRMED", summary(summary), items);
        }
    }

    public CommandResult execute(long actor, String plan, NasCopyCleanupDtos.CommandRequest request, String key) {
        return command(actor, plan, request, null, key, JdbcNasCopyCleanupCommandLedger.Operation.EXECUTE);
    }

    public CommandResult retry(long actor, String plan, NasCopyCleanupDtos.CommandRequest request, String key) {
        return command(actor, plan, request, null, key, JdbcNasCopyCleanupCommandLedger.Operation.RETRY);
    }

    public CommandResult pause(long actor, String plan, NasCopyCleanupDtos.PauseRequest request, String key) {
        return command(actor, plan, null, request, key, JdbcNasCopyCleanupCommandLedger.Operation.PAUSE);
    }

    private CommandResult command(long actor, String plan, NasCopyCleanupDtos.CommandRequest request,
        NasCopyCleanupDtos.PauseRequest pause, String key, JdbcNasCopyCleanupCommandLedger.Operation operation) {
        try (var admitted = gate.open(FileWorkGate.Kind.CLEANUP)) {
            requireAdministrator(actor);
            String manifest = operation == JdbcNasCopyCleanupCommandLedger.Operation.PAUSE
                ? pause == null ? null : pause.manifestSha256() : request == null ? null : request.manifestSha256();
            Long version = operation == JdbcNasCopyCleanupCommandLedger.Operation.PAUSE
                ? pause == null ? null : pause.expectedRowVersion() : request == null ? null : request.expectedRowVersion();
            Integer limit = operation == JdbcNasCopyCleanupCommandLedger.Operation.PAUSE
                ? 0 : request == null ? null : request.limit();
            NasCopyCleanupPolicy.require(manifest != null && manifest.matches("[a-f0-9]{64}") && version != null
                && version >= 0 && limit != null && (operation == JdbcNasCopyCleanupCommandLedger.Operation.PAUSE
                    ? limit == 0 : limit >= 1 && limit <= 10), "NAS_COPY_COMMAND_INVALID");
            String idempotency = keyDigest(key);
            long project = projectOf(plan);
            var commands = NasCopyCleanupCommandApplication.fromSharedJdbc(jdbc, properties, roles, projects, locks,
                verifier, objects, this::auditCommand, clock, gate);
            var result = switch (operation) {
                case EXECUTE -> commands.execute(project, actor, plan, idempotency, manifest, version, limit);
                case RETRY -> commands.retry(project, actor, plan, idempotency, manifest, version, limit);
                case PAUSE -> commands.pause(project, actor, plan, idempotency, manifest, version);
            };
            var stored = result.command();
            if (stored == null) return new CommandResult(plan, result.outcome().name(), null, null, null);
            var receipt = stored.receipt();
            return new CommandResult(plan, result.outcome().name(), stored.operation().name(), stored.status(),
                receipt == null ? null : new CommandReceipt(receipt.planHandle(), receipt.planStatus(), receipt.rowVersion(),
                    receipt.readyItems(), receipt.retainedItems(), receipt.absentItems(), receipt.uncertainItems(), receipt.failedItems()));
        }
    }

    private void auditCommand(NasCopyCleanupCommandApplication.Event event) {
        var details = new java.util.LinkedHashMap<String, Object>();
        details.put("operation", event.operation().name());
        details.put("phase", event.phase());
        details.put("status", event.status());
        details.put("rowVersion", event.rowVersion());
        if (event.itemHandle() != null) details.put("itemHandle", event.itemHandle());
        audit.record(event.projectId(), "data-steward", "storage.copy.cleanup.command",
            "NAS_COPY_CLEANUP_PLAN", event.planHandle(), event.actorId(), details);
    }

    private long projectOf(String plan) {
        NasCopyCleanupPolicy.require(plan != null
            && plan.matches("ncp_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), "NAS_COPY_PLAN_NOT_FOUND");
        try {
            var rows = jdbc.queryForList("SELECT project_id FROM data_nas_copy_cleanup_plans WHERE plan_handle=:plan LIMIT 2",
                Map.of("plan", plan));
            NasCopyCleanupPolicy.require(rows.size() == 1 && rows.getFirst().get("project_id") instanceof Number,
                "NAS_COPY_PLAN_NOT_FOUND");
            long project = ((Number) rows.getFirst().get("project_id")).longValue();
            NasCopyCleanupPolicy.require(project > 0, "NAS_COPY_PLAN_NOT_FOUND");
            return project;
        } catch (com.zhuoyu.delivery.shared.exception.BusinessException denied) { throw denied; }
        catch (RuntimeException unavailable) { throw NasCopyCleanupPolicy.rejected("NAS_COPY_PLAN_READ_UNAVAILABLE"); }
    }

    private void requireAdministrator(long actor) {
        NasCopyCleanupPolicy.require(properties.isEnabled(), "NAS_COPY_CLEANUP_DISABLED");
        NasCopyCleanupPolicy.require(actor > 0, "NAS_COPY_AUTHORIZATION_SCOPE_INVALID");
        NasCopyCleanupPolicy.require(!TransactionSynchronizationManager.isActualTransactionActive()
            && !TransactionSynchronizationManager.isSynchronizationActive()
            && TransactionSynchronizationManager.getResourceMap().isEmpty(), "NAS_COPY_IO_TRANSACTION_FORBIDDEN");
        roles.requireSuperAdmin(actor);
    }

    private static String keyDigest(String key) {
        NasCopyCleanupPolicy.require(key != null && !key.isEmpty() && key.length() <= 128
            && key.chars().allMatch(value -> value >= 33 && value <= 126), "NAS_COPY_IDEMPOTENCY_KEY_INVALID");
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception unavailable) { throw NasCopyCleanupPolicy.rejected("NAS_COPY_IDEMPOTENCY_KEY_INVALID"); }
    }

    private static PlanSummary summary(JdbcNasCopyCleanupPlanReader.Summary source) {
        return new PlanSummary(source.planHandle(), source.status(), source.manifestDigest(), source.rowVersion(),
            source.cutoffAt(), source.expiresAt(), source.expired(), source.maxDeleteBytes(), source.itemCounts());
    }

    public record PlanSummary(String planHandle, String status, String manifestSha256, long rowVersion,
        Instant cutoffAt, Instant expiresAt, boolean expired, long maxDeleteBytes, Map<String, Long> itemCounts) {
        public PlanSummary { itemCounts = Map.copyOf(itemCounts); }
    }
    public record PlanResult(String planHandle, String outcome, PlanSummary summary,
        List<NasCopyCleanupDtos.PlanItem> items) {
        public PlanResult { items = List.copyOf(items); }
    }
    public record CommandReceipt(String planHandle, String planStatus, long rowVersion, Long readyItems,
        Long retainedItems, Long absentItems, Long uncertainItems, Long failedItems) { }
    public record CommandResult(String planHandle, String outcome, String operation, String status,
        CommandReceipt receipt) { }
}
