package com.zhuoyu.delivery.datasteward.nas.initialization;

import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository.conflict;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectDiscovery;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectPreflight;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRoot;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class NasRootAdmissionService {
    private final NasProjectRootScanner scanner;
    private final NasRootAdmissionRepository repository;
    private final SystemRoleApplicationService roles;
    private final AuditLogApplicationService audit;
    private final NasInitializationApplicationService initialization;
    private final TransactionTemplate transaction;
    private final boolean enabled;

    public NasRootAdmissionService(NasProjectRootScanner scanner, NasRootAdmissionRepository repository,
        SystemRoleApplicationService roles, AuditLogApplicationService audit, PlatformTransactionManager manager,
        NasInitializationApplicationService initialization,
        @Value("${delivery.nas.initialization.enabled:false}") boolean enabled) {
        this.scanner = scanner;
        this.repository = repository;
        this.roles = roles;
        this.audit = audit;
        this.initialization = initialization;
        this.enabled = enabled;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(15);
    }

    public NasProjectDiscovery discover(long actor) {
        requireEnabled();
        roles.requireSuperAdmin(actor);
        var snapshot = scanner.scan();
        return inTransaction(actor, () -> {
            var result = repository.save(actor, snapshot);
            audit.record(null, "data-steward", "nas.initialization.discover", "NAS_ROOT_DISCOVERY", result.scanHandle(), actor,
                Map.of("projectCount", result.projects().size(), "excludedCount", result.excludedEntries()));
            return result;
        });
    }

    public NasProjectPreflight preflight(long actor, String candidateHandle) {
        requireEnabled();
        requireHandle(candidateHandle);
        roles.requireSuperAdmin(actor);
        var candidate = repository.require(actor, candidateHandle, false);
        requireCurrent(candidate, scanner.scan());
        return inTransaction(actor, () -> repository.resolve(repository.require(actor, candidateHandle, true)).view());
    }

    public NasInitializationRoot admitExisting(long actor, String candidateHandle, long expectedCandidateVersion) {
        requireEnabled();
        requireHandle(candidateHandle);
        if (expectedCandidateVersion < 0) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        roles.requireSuperAdmin(actor);
        return inTransaction(actor, () -> {
            var candidate = repository.require(actor, candidateHandle, true);
            requireCurrent(candidate, scanner.scan());
            var resolution = repository.resolve(candidate);
            if (!resolution.view().canInitialize() || resolution.projectId() == null || resolution.mappingId() == null) {
                throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
            }
            var root = initialization.register(actor, resolution.projectId(), resolution.mappingId(), candidate.identity(), "nas-authority-v1");
            if (repository.admit(candidate, resolution.projectId(), expectedCandidateVersion)) {
                audit.record(resolution.projectId(), "data-steward", "nas.initialization.admit", "NAS_ROOT_DISCOVERY",
                    candidateHandle, actor, Map.of("projectHandle", root.projectHandle(), "ruleVersion", root.ruleVersion()));
            }
            requireCurrent(candidate, scanner.scan());
            return root;
        });
    }

    public NasInitializationRoot rebind(long actor, String candidateHandle, long expectedCandidateVersion,
                                       String projectHandle, long expectedRootVersion) {
        requireEnabled();
        requireHandle(candidateHandle);
        if (projectHandle == null || !projectHandle.matches("nsp_[a-f0-9-]{36}")
            || expectedRootVersion < 0 || expectedCandidateVersion < 0) {
            throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        }
        roles.requireSuperAdmin(actor);
        return inTransaction(actor, () -> {
            var candidate = repository.require(actor, candidateHandle, true);
            var snapshot = scanner.scan();
            requireCurrent(candidate, snapshot);
            var resolution = repository.resolve(candidate);
            if (!projectHandle.equals(resolution.view().projectHandle())) throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
            if (candidate.admittedProject() != null && resolution.view().canInitialize()
                && candidate.admittedProject().equals(resolution.projectId())) {
                return initialization.register(actor, resolution.projectId(), resolution.mappingId(), candidate.identity(), "nas-authority-v1");
            }
            if (!"RENAME_REVIEW".equals(resolution.view().disposition())) throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
            var oldPath = repository.mappingPath(projectHandle);
            if (snapshot.roots().stream().anyMatch(root -> root.path().equals(oldPath))) throw conflict("NAS_ROOT_OLD_PATH_OCCUPIED");
            var root = initialization.rebindVerified(actor, projectHandle, expectedRootVersion, candidate.identity(), candidate.path().toString());
            var after = repository.resolve(candidate);
            if (!after.view().canInitialize() || after.projectId() == null) throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
            repository.admit(candidate, after.projectId(), expectedCandidateVersion);
            requireCurrent(candidate, scanner.scan());
            return root;
        });
    }

    private static void requireCurrent(NasRootAdmissionRepository.Candidate candidate, NasProjectRootScanner.Snapshot snapshot) {
        boolean same = candidate.authority().equals(snapshot.authorityIdentityDigest()) && snapshot.roots().stream().anyMatch(root ->
            root.path().equals(candidate.path()) && Objects.equals(root.identityDigest(), candidate.identity()));
        if (!same) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
    }

    private <T> T inTransaction(long actor, Supplier<T> operation) {
        requireEnabled();
        if (TransactionSynchronizationManager.isActualTransactionActive()
            && (TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))) {
            throw conflict("NAS_INITIALIZATION_ISOLATION_REQUIRED");
        }
        return transaction.execute(ignored -> {
            roles.lockSuperAdminManagementWrite(actor, List.of());
            return operation.get();
        });
    }

    private void requireEnabled() {
        if (!enabled) throw conflict("NAS_INITIALIZATION_DISABLED", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static void requireHandle(String handle) {
        if (handle == null || !handle.matches("nsc_[a-f0-9-]{36}")) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
    }
}
