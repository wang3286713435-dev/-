package com.zhuoyu.delivery.datasteward.nas.initialization;

import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository.conflict;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRoot;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class NasInitializationApplicationService {
    private final NasInitializationRepository repository;
    private final SystemRoleApplicationService roles;
    private final AuthorizationMutationLockService locks;
    private final AuditLogApplicationService audit;
    private final AssetPathMappingRepository mappings;
    private final TransactionTemplate transaction;
    private final boolean enabled;

    public NasInitializationApplicationService(NasInitializationRepository repository, SystemRoleApplicationService roles,
        AuthorizationMutationLockService locks, AuditLogApplicationService audit, PlatformTransactionManager manager,
        AssetPathMappingRepository mappings,
        @Value("${delivery.nas.initialization.enabled:false}") boolean enabled) {
        this.repository = repository;
        this.roles = roles;
        this.locks = locks;
        this.audit = audit;
        this.mappings = mappings;
        this.enabled = enabled;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(15);
    }

    // Server-owned discovery/preflight only; never accept a proof digest from a client.
    public NasInitializationRoot register(long actor, long project, long mapping, String identity, String rules) {
        requireText(identity, "[a-f0-9]{64}");
        requireText(rules, "[A-Za-z0-9._-]{1,64}");
        return inTransaction(() -> {
            authorize(actor, project);
            String mappingDigest = repository.requireMapping(project, mapping);
            var result = repository.register(project, mapping, mappingDigest, identity, rules);
            if (result.created()) audit.record(project, "data-steward", "nas.initialization.register",
                "NAS_INITIALIZATION_ROOT", result.root().handle(), actor, Map.of("ruleVersion", rules));
            return result.root().view();
        });
    }

    public NasInitializationRun start(long actor, String projectHandle, long expectedRootVersion,
                                     String idempotencyKey, String mode) {
        return startPrepared(actor, projectHandle, expectedRootVersion, idempotencyKey, mode, null).run();
    }

    NasInitializationRepository.StartedRun startPrepared(long actor, String projectHandle, long expectedRootVersion,
                                                        String idempotencyKey, String mode, String requestScope) {
        requireText(idempotencyKey, "[A-Za-z0-9._-]{8,128}");
        requireText(mode, "INITIALIZE|REBUILD|RECONCILE");
        if (requestScope != null) requireText(requestScope, "[a-f0-9]{64}");
        if (expectedRootVersion < 0) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        return inTransaction(() -> {
            var root = scope(actor, projectHandle);
            String request = digest(mode + ":" + expectedRootVersion + ":" + root.identity() + ":" + root.rules()
                + (requestScope == null ? "" : ":" + requestScope));
            var result = repository.start(root, actor, expectedRootVersion, digest(idempotencyKey), request, mode);
            var run = result.run();
            if (result.created()) {
                audit.record(root.projectId(), "data-steward", "nas.initialization.start", "NAS_INITIALIZATION_RUN",
                    run.runHandle(), actor, Map.of("generation", run.generation(), "mode", mode));
            }
            return result;
        });
    }

    /** A completed generation is the only automatic admission boundary. User pause/cancel/failure wins. */
    NasInitializationRun synchronizeCompleted(NasInitializationRepository.SyncCandidate candidate) {
        return inTransaction(() -> {
            var root=scope(candidate.actor(),candidate.projectHandle());
            if(root.rowVersion()!=candidate.rootVersion() || root.latestGeneration()!=root.publishedGeneration())
                throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
            var previous=repository.currentRun(root);
            if(!previous.runHandle().equals(candidate.completedRun())
                || previous.status()!=com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.COMPLETED)
                throw conflict("NAS_INITIALIZATION_STATE_INVALID");
            var started=repository.start(root,candidate.actor(),candidate.rootVersion(),
                digest("continuous-sync-"+candidate.completedRun()),
                digest("RECONCILE:"+candidate.completedRun()+":"+root.identity()+":"+root.rules()),"RECONCILE");
            if(started.created()) audit.record(root.projectId(),"data-steward","nas.synchronization.start",
                "NAS_INITIALIZATION_RUN",started.run().runHandle(),candidate.actor(),
                Map.of("previousRun",candidate.completedRun(),"generation",started.run().generation()));
            return started.run();
        });
    }

    NasInitializationRoot rebindVerified(long actor, String handle, long expectedVersion, String identity, String nextPath) {
        return inTransaction(() -> {
            var root = scope(actor, handle);
            if (root.rowVersion() != expectedVersion) throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
            if (!root.identity().equals(identity)) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            String nextDigest = digest(nextPath);
            if (root.mappingDigest().equals(nextDigest)) throw conflict("NAS_INITIALIZATION_STATE_INVALID");
            if (!mappings.rebindExactNasRoot(root.mappingId(), root.projectId(), root.mappingDigest(), nextPath, actor)) {
                throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            }
            var rebound = repository.rebind(root, nextDigest, actor);
            audit.record(root.projectId(), "data-steward", "nas.initialization.rebind", "NAS_INITIALIZATION_ROOT", handle, actor,
                Map.of("previousPathDigest", root.mappingDigest(), "nextPathDigest", nextDigest,
                    "previousGeneration", root.latestGeneration(), "fencedGeneration", rebound.latestGeneration()));
            return rebound.view();
        });
    }

    public NasInitializationRun get(long actor, String projectHandle, String runHandle) {
        requireRunHandle(runHandle);
        return inTransaction(() -> repository.runView(scope(actor, projectHandle), runHandle));
    }

    public com.zhuoyu.delivery.shared.contract.nas.NasInitializationRunPage history(long actor, String projectHandle, Long beforeGeneration, int limit) {
        NasInitializationRepository.requireHistoryPage(beforeGeneration, limit);
        return inTransaction(() -> repository.history(scope(actor, projectHandle), beforeGeneration, limit));
    }

    public NasInitializationRun cancel(long actor, String projectHandle, String runHandle, long expected) {
        return transition(actor, projectHandle, runHandle, expected, false);
    }

    public NasInitializationRun pause(long actor, String projectHandle, String runHandle, long expected) {
        requireRunHandle(runHandle);
        if (expected < 0) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        return inTransaction(() -> {
            var root = scope(actor, projectHandle);
            var before = repository.run(root, runHandle);
            var after = repository.pause(root, runHandle, expected, actor);
            if (before.rowVersion() != after.rowVersion()) audit.record(root.projectId(), "data-steward",
                "nas.initialization.pause", "NAS_INITIALIZATION_RUN", runHandle, actor,
                Map.of("generation", after.generation(), "rowVersion", after.rowVersion()));
            return after;
        });
    }

    public NasInitializationRun resume(long actor, String projectHandle, String runHandle, long expected) {
        return transition(actor, projectHandle, runHandle, expected, true);
    }

    NasInitializationRun retryFailed(long actor, String projectHandle, String runHandle, long expected, String verifiedIdentity) {
        requireRunHandle(runHandle);
        requireText(verifiedIdentity, "[a-f0-9]{64}");
        if (expected < 0) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        return inTransaction(() -> {
            var root = scope(actor, projectHandle);
            if (!root.identity().equals(verifiedIdentity)) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            var before = repository.run(root, runHandle);
            if (before.status() != com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.FAILED
                && before.status() != com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.QUEUED)
                throw conflict("NAS_INITIALIZATION_STATE_INVALID");
            var after = repository.transition(root, runHandle, expected, true, actor);
            if (before.rowVersion()!=after.rowVersion() && before.phase().ordinal()>=NasInitializationPhase.OBJECTIFY.ordinal()) {
                repository.resetIntakeRetries(runHandle);
                after = repository.run(root, runHandle);
            }
            if (before.rowVersion() != after.rowVersion()) audit.record(root.projectId(), "data-steward",
                "nas.initialization.retry-failed", "NAS_INITIALIZATION_RUN", runHandle, actor,
                Map.of("generation", after.generation(), "rowVersion", after.rowVersion()));
            return after;
        });
    }

    private NasInitializationRun transition(long actor, String projectHandle, String handle, long expected, boolean resume) {
        requireRunHandle(handle);
        return inTransaction(() -> {
            var root = scope(actor, projectHandle);
            var before = repository.run(root, handle);
            var after = repository.transition(root, handle, expected, resume, actor);
            if (before.rowVersion() != after.rowVersion()) audit.record(root.projectId(), "data-steward",
                resume ? "nas.initialization.resume" : "nas.initialization.cancel", "NAS_INITIALIZATION_RUN", handle,
                actor, Map.of("generation", after.generation(), "rowVersion", after.rowVersion()));
            return after;
        });
    }

    public NasInitializationLease claim(long actor, String projectHandle, String handle, long expected, String worker, int seconds) {
        requireRunHandle(handle);
        requireText(worker, "[A-Za-z0-9._-]{1,80}");
        if (seconds < 30 || seconds > 120) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        return inTransaction(() -> repository.claim(scope(actor, projectHandle), handle, expected, worker, seconds, actor));
    }

    public NasInitializationLease checkpoint(NasInitializationLease lease, NasInitializationPhase phase,
                                            NasInitializationProgress progress, String cursor) {
        if (lease == null || lease.token() == null) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        requireRunHandle(lease.runHandle());
        requireText(cursor, "[A-Za-z0-9_-]{0,2048}");
        return inTransaction(() -> repository.checkpoint(scope(lease.actorId(), lease.projectHandle()), lease, phase, progress, cursor));
    }

    // Internal worker capability. Authorization/root locks precede every run or staging lock.
    <T> T withLease(NasInitializationLease lease,
                    java.util.function.BiFunction<NasInitializationRepository.Root, NasInitializationRun, T> operation) {
        if (lease == null || lease.token() == null) throw conflict("NAS_INITIALIZATION_LEASE_LOST");
        return inTransaction(() -> {
            var root = scope(lease.actorId(), lease.projectHandle());
            var run = repository.requireLease(root, lease);
            return operation.apply(root, run);
        });
    }

    private static void requireRunHandle(String handle) { requireText(handle, "nsr_[a-f0-9-]{36}"); }

    private NasInitializationRepository.Root scope(long actor, String projectHandle) {
        requireText(projectHandle, "nsp_[a-f0-9-]{36}");
        roles.requireSuperAdmin(actor);
        var before = repository.root(projectHandle, false);
        authorize(actor, before.projectId());
        if (!repository.requireMapping(before.projectId(), before.mappingId()).equals(before.mappingDigest())) {
            throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
        }
        return repository.root(projectHandle, true);
    }

    private void authorize(long actor, long project) {
        locks.lockSuperAdminMutex();
        repository.lockProject(project);
        locks.lockProjectsForSuperAdminMutation(List.of(project));
        locks.lockUsersForSuperAdminMutation(List.of(actor));
        roles.requireSuperAdmin(actor);
    }

    private <T> T inTransaction(Supplier<T> operation) {
        if (!enabled) throw conflict("NAS_INITIALIZATION_DISABLED", HttpStatus.SERVICE_UNAVAILABLE);
        if (TransactionSynchronizationManager.isActualTransactionActive()
            && (TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))) {
            throw conflict("NAS_INITIALIZATION_ISOLATION_REQUIRED");
        }
        return transaction.execute(ignored -> operation.get());
    }

    private static void requireText(String value, String pattern) {
        if (value == null || !value.matches(pattern)) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
