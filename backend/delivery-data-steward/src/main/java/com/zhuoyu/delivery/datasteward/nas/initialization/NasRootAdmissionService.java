package com.zhuoyu.delivery.datasteward.nas.initialization;

import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository.conflict;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectDiscovery;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectPreflight;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRoot;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStartRequest;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationMode;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationResumeRequest;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus;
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
    private final NasProjectProvisioningPort provisioner;
    private final TransactionTemplate transaction;
    private final boolean enabled;
    private com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataIntentRepository metadata;
    private com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataBoundary metadataBoundary;

    private NasRemountRecovery remountRecovery;

    @org.springframework.beans.factory.annotation.Autowired
    void configureRemountRecovery(NasRemountRecovery recovery) { this.remountRecovery = recovery; }

    @org.springframework.beans.factory.annotation.Autowired
    void configureMetadata(com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataIntentRepository metadata,
        com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataBoundary boundary) {
        this.metadata=metadata;this.metadataBoundary=boundary;
    }


    public NasRootAdmissionService(NasProjectRootScanner scanner, NasRootAdmissionRepository repository,
        SystemRoleApplicationService roles, AuditLogApplicationService audit, PlatformTransactionManager manager,
        NasInitializationApplicationService initialization, NasProjectProvisioningPort provisioner,
        @Value("${delivery.nas.initialization.enabled:false}") boolean enabled) {
        this.scanner = scanner;
        this.repository = repository;
        this.roles = roles;
        this.audit = audit;
        this.initialization = initialization;
        this.provisioner = provisioner;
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
        return inTransaction(actor, () -> {
            var resolution = repository.resolve(repository.require(actor, candidateHandle, true));
            var view = resolution.view();
            String latest = resolution.projectId() == null ? null : repository.latestRun(resolution.projectId());
            var run = latest == null || view.projectHandle() == null ? null : initialization.get(actor, view.projectHandle(), latest);
            return new NasProjectPreflight(view.candidateHandle(), view.name(), view.disposition(), view.canInitialize(),
                view.projectHandle(), view.rootRowVersion(), view.reasonCode(), view.candidateRowVersion(), view.proofExpiresAt(),
                view.canCreateProject(), run);
        });
    }

    public NasInitializationRoot admitExisting(long actor, String candidateHandle, long expectedCandidateVersion) {
        requireEnabled();
        requireHandle(candidateHandle);
        if (expectedCandidateVersion < 0) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        roles.requireSuperAdmin(actor);
        return inTransaction(actor, () -> {
            var candidate = repository.require(actor, candidateHandle, true);
            requireCurrent(candidate, scanner.scan());
            var root = admitCurrent(actor, candidate, expectedCandidateVersion);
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

    public NasInitializationRun initialize(long actor, String candidateHandle, String idempotencyKey,
                                           NasInitializationStartRequest request) {
        requireEnabled();
        requireHandle(candidateHandle);
        if (request == null || request.expectedCandidateRowVersion() == null || request.expectedCandidateRowVersion() < 0
            || request.expectedRootRowVersion() == null || request.expectedRootRowVersion() < 0 || request.mode() == null
            || request.createProject() == null || !request.isCreationOptionsValid()
            || request.projectManagerUserId() != null && request.projectManagerUserId() <= 0
            || !Boolean.TRUE.equals(request.createProject()) && request.projectManagerUserId() != null
            || Boolean.TRUE.equals(request.createProject()) && request.mode() != NasInitializationMode.INITIALIZE
            || idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9._-]{8,128}")) {
            throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        }
        roles.requireSuperAdmin(actor);
        if(metadata==null && (request.creationKind()!=null || request.projectAttributes()!=null))
            throw conflict("NAS_METADATA_NOT_CONFIGURED");
        var values=metadata==null || !request.createProject()?null:
            metadata.normalize(repository.require(actor,candidateHandle,false).name(),request.projectAttributes());
        String metadataScope=request.creationKind()==null && request.projectAttributes()==null?"":":"+metadata.requestDigest(values,request.effectiveCreationKind());
        String scope = NasInitializationApplicationService.digest(candidateHandle + ":"
            + request.expectedCandidateRowVersion() + ":" + request.expectedRootRowVersion() + ":"
            + request.mode().name() + ":" + request.createProject() + ":"
            + (request.projectManagerUserId() == null ? "none" : request.projectManagerUserId().toString())
            + ":" + NasInitializationApplicationService.digest(idempotencyKey) + metadataScope);
        return inTransaction(actor, request.projectManagerUserId() == null ? List.of() : List.of(request.projectManagerUserId()), () -> {
            var candidate = repository.require(actor, candidateHandle, true);
            requireCurrent(candidate, scanner.scan());
            boolean createdProject = false;
            NasInitializationRoot root;
            if (request.createProject()) {
                if (candidate.admittedProject() == null) {
                    if (candidate.version() != request.expectedCandidateRowVersion()
                        || request.expectedRootRowVersion() != 0 || !"NEW_PROJECT".equals(repository.resolve(candidate).view().disposition())) {
                        throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
                    }
                    if(request.effectiveCreationKind()==com.zhuoyu.delivery.shared.contract.nas.NasProjectCreationKind.EMPTY_FOLDER) {
                        try {metadataBoundary.requireEmpty(scanner.admitWorkerRoot(candidate.path(),candidate.identity(),candidate.handle()));}
                        catch(com.zhuoyu.delivery.datasteward.nas.metadata.MetadataFailure failure){throw conflict("NAS_METADATA_"+failure.reason().name());}
                    }
                    var prepared = provisioner.create(actor, candidate.name(), candidate.path().toString(), request.projectManagerUserId());
                    if(values!=null && prepared!=null)metadata.freeze(actor,prepared.projectId(),candidate.identity(),scope,request.effectiveCreationKind(),values);
                    var resolution = repository.resolve(candidate);
                    if (prepared == null || !resolution.view().canInitialize()
                        || !Long.valueOf(prepared.projectId()).equals(resolution.projectId())
                        || !Long.valueOf(prepared.mappingId()).equals(resolution.mappingId())) {
                        throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
                    }
                    root = initialization.register(actor, prepared.projectId(), prepared.mappingId(), candidate.identity(), "nas-authority-v1");
                    repository.admitCreated(candidate, prepared.projectId(), request.expectedCandidateRowVersion(), scope);
                    recordAdmission(actor, candidate, prepared.projectId(), root);
                    createdProject = true;
                } else {
                    if (!scope.equals(repository.admissionRequest(candidate))) throw conflict("NAS_INITIALIZATION_IDEMPOTENCY_CONFLICT");
                    root = admitCurrent(actor, candidate, request.expectedCandidateRowVersion());
                }
            } else {
                root = admitCurrent(actor, candidate, request.expectedCandidateRowVersion());
            }
            var started = initialization.startPrepared(actor, root.projectHandle(), request.expectedRootRowVersion(),
                idempotencyKey, request.mode().name(), scope);
            if (started.created() && candidate.version() != request.expectedCandidateRowVersion()) {
                throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
            }
            if (started.created() && !createdProject) {
                var resolution = repository.resolve(candidate);
                if (resolution.projectId() == null) throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
                provisioner.ensureInfrastructure(actor, resolution.projectId());
            }
            requireCurrent(candidate, scanner.scan());
            return started.run();
        });
    }

    private NasInitializationRoot admitCurrent(long actor, NasRootAdmissionRepository.Candidate candidate, long expectedVersion) {
        var resolution = repository.resolve(candidate);
        if (!resolution.view().canInitialize() || resolution.projectId() == null || resolution.mappingId() == null) {
            throw conflict("NAS_INITIALIZATION_PREFLIGHT_BLOCKED");
        }
        var root = initialization.register(actor, resolution.projectId(), resolution.mappingId(), candidate.identity(), "nas-authority-v1");
        if (repository.admit(candidate, resolution.projectId(), expectedVersion)) recordAdmission(actor, candidate, resolution.projectId(), root);
        return root;
    }

    public NasInitializationRun resume(long actor, String projectHandle, String runHandle, NasInitializationResumeRequest request) {
        requireEnabled();
        if (request == null || request.expectedCandidateRowVersion() == null || request.expectedCandidateRowVersion() < 0
            || request.expectedRowVersion() == null || request.expectedRowVersion() < 0
            || projectHandle == null || !projectHandle.matches("nsp_[a-f0-9-]{36}")
            || runHandle == null || !runHandle.matches("nsr_[a-f0-9-]{36}")) {
            throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        }
        requireHandle(request.candidateHandle());
        roles.requireSuperAdmin(actor);
        return inTransaction(actor, () -> {
            var candidate = repository.require(actor, request.candidateHandle(), true);
            requireCurrent(candidate, scanner.scan());
            var resolution = repository.resolve(candidate);
            if (!resolution.view().canInitialize() || !projectHandle.equals(resolution.view().projectHandle())) {
                throw conflict("NAS_ROOT_PROJECT_CONFLICT");
            }
            var before = initialization.get(actor, projectHandle, runHandle);
            if (before.status() != NasInitializationStatus.QUEUED && candidate.version() != request.expectedCandidateRowVersion()) {
                throw conflict("NAS_INITIALIZATION_VERSION_CONFLICT");
            }
            admitCurrent(actor, candidate, request.expectedCandidateRowVersion());
            var resumed = initialization.resume(actor, projectHandle, runHandle, request.expectedRowVersion());
            requireCurrent(candidate, scanner.scan());
            return resumed;
        });
    }

    public NasInitializationRun retryFailed(long actor, String projectHandle, String runHandle, long expected) {
        requireEnabled();
        if (projectHandle == null || !projectHandle.matches("nsp_[a-f0-9-]{36}")
            || runHandle == null || !runHandle.matches("nsr_[a-f0-9-]{36}") || expected < 0)
            throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        roles.requireSuperAdmin(actor);
        if (remountRecovery != null) {
            var recovered = remountRecovery.recoverIfRemounted(actor, projectHandle, runHandle, expected);
            if (recovered != null) return recovered;
        }
        return inTransaction(actor, () -> {
            var path = repository.mappingPath(projectHandle);
            var matches = scanner.scan().roots().stream().filter(root -> root.path().equals(path)).toList();
            if (matches.size() != 1 || matches.getFirst().identityDigest() == null)
                throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            String identity = matches.getFirst().identityDigest();
            var result = initialization.retryFailed(actor, projectHandle, runHandle, expected, identity);
            var after = scanner.scan().roots().stream()
                .filter(root -> root.path().equals(path) && identity.equals(root.identityDigest())).toList();
            if (after.size() != 1) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
            return result;
        });
    }

    private void recordAdmission(long actor, NasRootAdmissionRepository.Candidate candidate, long project, NasInitializationRoot root) {
        audit.record(project, "data-steward", "nas.initialization.admit", "NAS_ROOT_DISCOVERY", candidate.handle(), actor,
            Map.of("projectHandle", root.projectHandle(), "ruleVersion", root.ruleVersion()));
    }

    private static void requireCurrent(NasRootAdmissionRepository.Candidate candidate, NasProjectRootScanner.Snapshot snapshot) {
        boolean same = candidate.authority().equals(snapshot.authorityIdentityDigest()) && snapshot.roots().stream().anyMatch(root ->
            root.path().equals(candidate.path()) && Objects.equals(root.identityDigest(), candidate.identity()));
        if (!same) throw conflict("NAS_INITIALIZATION_SOURCE_CHANGED");
    }

    private <T> T inTransaction(long actor, Supplier<T> operation) {
        return inTransaction(actor, List.of(), operation);
    }

    private <T> T inTransaction(long actor, List<Long> relatedUsers, Supplier<T> operation) {
        requireEnabled();
        if (TransactionSynchronizationManager.isActualTransactionActive()
            && (TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))) {
            throw conflict("NAS_INITIALIZATION_ISOLATION_REQUIRED");
        }
        return transaction.execute(ignored -> {
            roles.lockSuperAdminManagementWrite(actor, relatedUsers);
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
