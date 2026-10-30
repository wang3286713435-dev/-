package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.number;
import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.require;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectBindingService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@FileWork(FileWorkGate.Kind.INTEGRITY_REPAIR)
public class SameContentReadRepairApplicationService {

    private static final String PREVIEW = "READ_REPAIR_PREVIEW";
    private static final String EXECUTE = "READ_REPAIR_EXECUTE";
    private static final String ROLLBACK = "READ_REPAIR_ROLLBACK";
    private static final Duration PREVIEW_TTL = Duration.ofMinutes(5);
    private static final Duration ROLLBACK_TTL = Duration.ofHours(24);
    private static final Set<String> PRIVATE_LOCATORS = Set.of("mapping_root", "source_locator", "target_bucket",
        "target_key", "target_physical_version", "target_etag");
    private final SameContentReadRepairRepository repository;
    private final ExactFileMaintenanceJournal journal;
    private final SameContentReadRepairVerifier verifier;
    private final RevisionObjectBindingService bindings;
    private final SystemRoleApplicationService roles;
    private final AuthorizationMutationLockService authorizationLocks;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    private final boolean enabled;

    SameContentReadRepairApplicationService(SameContentReadRepairRepository repository,
        ExactFileMaintenanceJournal journal, SameContentReadRepairVerifier verifier,
        RevisionObjectBindingService bindings, SystemRoleApplicationService roles,
        AuthorizationMutationLockService authorizationLocks, PlatformTransactionManager manager,
        ObjectMapper mapper, @Value("${delivery.storage.governance.read-repair.enabled:false}") boolean enabled) {
        this.repository = repository;
        this.journal = journal;
        this.verifier = verifier;
        this.bindings = bindings;
        this.roles = roles;
        this.authorizationLocks = authorizationLocks;
        this.transactions = new TransactionTemplate(manager);
        this.mapper = mapper;
        this.enabled = enabled;
    }

    public PreviewResult preview(long projectId, long actorId, PreviewRequest request) {
        authorize(actorId);
        require(request != null && request.fileId() > 0 && request.targetObjectVersionId() > 0,
            "READ_REPAIR_TARGET_REQUIRED");
        String requestHash = digest(request.fileId() + ":" + request.targetObjectVersionId());
        var existing = journal.find(projectId, actorId, PREVIEW, request.requestId(), false);
        if (existing.isPresent()) {
            require(requestHash.equals(existing.get().requestHash()), "FILE_MAINTENANCE_IDEMPOTENCY_CONFLICT");
            return previewResult(request.requestId(), existing.get().details());
        }
        var before = repository.snapshot(projectId, request.fileId(), request.targetObjectVersionId(), false);
        SameContentReadRepairPolicy.requireRepairable(before);
        var proof = verifier.verify(before);
        return transactions.execute(status -> {
            lockAuthorization(actorId);
            var replay = journal.find(projectId, actorId, PREVIEW, request.requestId(), true);
            if (replay.isPresent()) {
                require(requestHash.equals(replay.get().requestHash()), "FILE_MAINTENANCE_IDEMPOTENCY_CONFLICT");
                return previewResult(request.requestId(), replay.get().details());
            }
            var state = repository.snapshot(projectId, request.fileId(), request.targetObjectVersionId(), true);
            require(redacted(before).equals(redacted(state)), "READ_REPAIR_PREVIEW_CHANGED");
            verifier.recheck(state, proof);
            ObjectNode details = mapper.createObjectNode();
            details.set("before", mapper.valueToTree(redacted(state)));
            details.put("previewHash", snapshotHash(state));
            details.put("expiresAt", Instant.now().plus(PREVIEW_TTL).toString());
            details.put("sourceObservedAt", Instant.now().toString());
            details.set("proof", proofJson(proof));
            journal.record(projectId, actorId, request.fileId(), PREVIEW, request.requestId(), requestHash, details);
            return previewResult(request.requestId(), details);
        });
    }

    public ExecutionResult execute(long projectId, long actorId, ExecuteRequest request) {
        authorize(actorId);
        require(request != null && request.confirmed(), "FILE_MAINTENANCE_CONFIRMATION_REQUIRED");
        String requestHash = digest(request.previewRequestId() + ":" + request.previewHash());
        try {
            return executeOnce(projectId, actorId, request, requestHash);
        } catch (BusinessException failure) {
            // A matching commit can become visible after our first receipt lookup.
            authorize(actorId);
            var completed = journal.find(projectId, actorId, EXECUTE, request.requestId(), false);
            if (completed.isPresent()) return replay(request.requestId(), requestHash, completed.get());
            throw failure;
        }
    }

    private ExecutionResult executeOnce(long projectId, long actorId, ExecuteRequest request, String requestHash) {
        var previous = journal.find(projectId, actorId, EXECUTE, request.requestId(), false);
        if (previous.isPresent()) return replay(request.requestId(), requestHash, previous.get());
        var plan = requirePreview(projectId, actorId, request, false);
        long fileId = plan.details().path("before").path("file_id").asLong();
        long targetId = plan.details().path("before").path("target_version_id").asLong();
        var current = repository.snapshot(projectId, fileId, targetId, false);
        require(snapshotHash(current).equals(request.previewHash()), "READ_REPAIR_PREVIEW_CHANGED");
        SameContentReadRepairPolicy.requireRepairable(current);
        var proof = verifier.verify(current);
        return transactions.execute(status -> {
            lockAuthorization(actorId);
            var lockedPlan = requirePreview(projectId, actorId, request, true);
            var replay = journal.find(projectId, actorId, EXECUTE, request.requestId(), true);
            if (replay.isPresent()) return replay(request.requestId(), requestHash, replay.get());
            var before = repository.snapshot(projectId, fileId, targetId, true);
            require(snapshotHash(before).equals(request.previewHash()), "READ_REPAIR_PREVIEW_CHANGED");
            SameContentReadRepairPolicy.requireRepairable(before);
            require(lockedPlan.details().path("proof").path("sourceIdentity").asText().equals(proof.sourceIdentity())
                && lockedPlan.details().path("proof").path("objectIdentity").asText().equals(proof.objectIdentity()),
                "READ_REPAIR_BYTES_CHANGED");
            verifier.recheck(before, proof);
            Instant sourceObservedAt = Instant.now();
            bindings.bindCurrent(projectId, fileId, number(before, "revision_id"), targetId,
                before.get("revision_checksum"), "SAME_CONTENT_REPAIR", actorId);
            repository.advanceReadEpochs(before, actorId);
            var after = repository.snapshot(projectId, fileId, targetId, true);
            require(number(after, "old_version_id") == targetId
                && number(after, "revision_id") == number(before, "revision_id"), "READ_REPAIR_POSTCONDITION_FAILED");
            ObjectNode details = mapper.createObjectNode();
            details.set("before", mapper.valueToTree(redacted(before)));
            details.set("after", mapper.valueToTree(redacted(after)));
            details.set("proof", proofJson(proof));
            details.put("completedAt", Instant.now().toString());
            details.put("sourceObservedAt", sourceObservedAt.toString());
            details.put("previewRequestId", request.previewRequestId());
            var recorded = journal.record(projectId, actorId, fileId, EXECUTE, request.requestId(), requestHash, details);
            return result(request.requestId(), recorded, false);
        });
    }

    public ExecutionResult rollback(long projectId, long actorId, RollbackRequest request) {
        authorize(actorId);
        require(request != null && request.confirmed(), "FILE_MAINTENANCE_CONFIRMATION_REQUIRED");
        String requestHash = digest(request.executionRequestId());
        return transactions.execute(status -> {
            lockAuthorization(actorId);
            var previous = journal.find(projectId, actorId, ROLLBACK, request.requestId(), true);
            if (previous.isPresent()) return replay(request.requestId(), requestHash, previous.get());
            var execution = journal.find(projectId, actorId, EXECUTE, request.executionRequestId(), true)
                .orElseThrow(() -> SameContentReadRepairPolicy.rejected("READ_REPAIR_EXECUTION_NOT_FOUND"));
            require("SUCCEEDED".equals(execution.status())
                && Instant.now().isBefore(Instant.parse(execution.details().path("completedAt").asText()).plus(ROLLBACK_TTL)),
                "READ_REPAIR_ROLLBACK_NOT_AVAILABLE");
            Map<String, String> before = mapper.convertValue(execution.details().path("before"), new TypeReference<>() { });
            Map<String, String> after = mapper.convertValue(execution.details().path("after"), new TypeReference<>() { });
            long targetId = number(before, "target_version_id");
            var current = repository.snapshot(projectId, execution.fileId(), targetId, true);
            require(redacted(current).equals(after), "READ_REPAIR_ROLLBACK_CHANGED");
            repository.restoreBinding(before, after);
            repository.advanceReadEpochs(current, actorId);
            var restored = repository.snapshot(projectId, execution.fileId(), targetId, true);
            require(number(restored, "binding_id") == number(before, "binding_id")
                && number(restored, "old_version_id") == number(before, "old_version_id"),
                "READ_REPAIR_ROLLBACK_POSTCONDITION_FAILED");
            journal.markRolledBack(execution.operationId());
            ObjectNode details = mapper.createObjectNode();
            details.set("before", mapper.valueToTree(redacted(current)));
            details.set("after", mapper.valueToTree(redacted(restored)));
            details.put("executionRequestId", request.executionRequestId());
            details.put("completedAt", Instant.now().toString());
            details.put("warning", "Only the old binding was restored; old readability and revoked tickets were not restored.");
            var recorded = journal.record(projectId, actorId, execution.fileId(), ROLLBACK,
                request.requestId(), requestHash, details);
            return result(request.requestId(), recorded, false);
        });
    }

    private ExactFileMaintenanceJournal.Receipt requirePreview(long projectId, long actorId,
                                                               ExecuteRequest request, boolean lock) {
        var plan = journal.find(projectId, actorId, PREVIEW, request.previewRequestId(), lock)
            .orElseThrow(() -> SameContentReadRepairPolicy.rejected("READ_REPAIR_PREVIEW_NOT_FOUND"));
        require(request.previewHash() != null && request.previewHash().matches("[0-9a-f]{64}")
            && request.previewHash().equals(plan.details().path("previewHash").asText())
            && Instant.now().isBefore(Instant.parse(plan.details().path("expiresAt").asText())),
            "READ_REPAIR_PREVIEW_EXPIRED_OR_CHANGED");
        return plan;
    }

    private void authorize(long actorId) {
        require(enabled, "READ_REPAIR_MAINTENANCE_DISABLED");
        roles.requireSuperAdmin(actorId);
    }

    private void lockAuthorization(long actorId) {
        authorizationLocks.lockSuperAdminMutex();
        authorizationLocks.lockUsersForSuperAdminMutation(List.of(actorId));
        roles.requireSuperAdmin(actorId);
    }

    private Map<String, String> redacted(Map<String, String> state) {
        var copy = new TreeMap<>(state);
        PRIVATE_LOCATORS.forEach(key -> copy.computeIfPresent(key, (ignored, value) -> digest(value)));
        return copy;
    }

    private String snapshotHash(Map<String, String> state) {
        try { return digest(mapper.writeValueAsString(redacted(state))); }
        catch (JsonProcessingException exception) {
            throw SameContentReadRepairPolicy.rejected("FILE_MAINTENANCE_SNAPSHOT_INVALID");
        }
    }

    private ObjectNode proofJson(SameContentReadRepairVerifier.Proof proof) {
        return mapper.createObjectNode().put("checksum", proof.checksum()).put("sizeBytes", proof.sizeBytes())
            .put("sourceIdentity", proof.sourceIdentity()).put("objectIdentity", proof.objectIdentity())
            .put("observedAt", proof.observedAt().toString());
    }

    private static String digest(String value) { return SameContentReadRepairVerifier.digest(value); }

    private static PreviewResult previewResult(String requestId, JsonNode details) {
        var state = details.path("before");
        return new PreviewResult(requestId, state.path("file_id").asLong(), state.path("revision_id").asLong(),
            state.path("old_version_id").asLong(), state.path("target_version_id").asLong(),
            state.path("binding_id").asLong(), state.path("file_row_version").asLong(),
            state.path("source_row_version").asLong(), state.path("revision_size").asLong(),
            state.path("revision_checksum").asText(), details.path("previewHash").asText(),
            Instant.parse(details.path("expiresAt").asText()),
            Instant.parse(details.path("sourceObservedAt").asText()));
    }

    private static ExecutionResult replay(String requestId, String hash, ExactFileMaintenanceJournal.Receipt receipt) {
        require(hash.equals(receipt.requestHash()), "FILE_MAINTENANCE_IDEMPOTENCY_CONFLICT");
        require("SUCCEEDED".equals(receipt.status()), "FILE_MAINTENANCE_EXECUTION_REVERTED");
        return result(requestId, receipt, true);
    }

    private static ExecutionResult result(String requestId, ExactFileMaintenanceJournal.Receipt receipt, boolean reused) {
        var after = receipt.details().path("after");
        return new ExecutionResult(requestId, receipt.status(), reused, receipt.fileId(),
            after.path("revision_id").asLong(), after.path("binding_id").asLong(),
            after.path("old_version_id").asLong(), after.path("file_row_version").asLong(),
            receipt.details().has("sourceObservedAt")
                ? Instant.parse(receipt.details().path("sourceObservedAt").asText()) : null);
    }

    public record PreviewRequest(@NotBlank String requestId, @Positive long fileId, @Positive long targetObjectVersionId) { }
    public record ExecuteRequest(@NotBlank String requestId, @NotBlank String previewRequestId,
                                 @NotBlank String previewHash, boolean confirmed) { }
    public record RollbackRequest(@NotBlank String requestId, @NotBlank String executionRequestId, boolean confirmed) { }
    public record PreviewResult(String requestId, long fileId, long revisionId, long oldObjectVersionId,
        long targetObjectVersionId, long currentBindingId, long fileRowVersion, long sourceRowVersion,
        long sizeBytes, String checksum, String previewHash, Instant expiresAt, Instant sourceObservedAt) { }
    public record ExecutionResult(String requestId, String status, boolean reused, long fileId, long revisionId,
        long bindingId, long objectVersionId, long fileRowVersion, Instant sourceObservedAt) { }
}
