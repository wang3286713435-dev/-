package com.zhuoyu.delivery.app.bimlw;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.audit.repository.AuditLogRepository;
import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetEventRepository;
import com.zhuoyu.delivery.datasteward.model.ModelIntegrationRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.JdbcBimLwV2IfcOnDemandNormalizationRepository;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacPendingWorkRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2RolloutAdmissionRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewProperties;
import java.time.Clock;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

/** Manually assembles the real repositories against the private fixture, without starting a worker. */
public final class MacLegacyIfcRealAdmissionFixture {
    private MacLegacyIfcRealAdmissionFixture() {}

    public static Scenario prepare(NamedParameterJdbcTemplate jdbc, PlatformTransactionManager manager, StorageService storage,
        Environment env, long userId, BimLwV2FileSubmissionService.ExpectedSubmissionSource source, long storageId) {
        return prepare(jdbc, manager, storage, env, userId, source, storageId, "text/plain");
    }

    public static Scenario prepare(NamedParameterJdbcTemplate jdbc, PlatformTransactionManager manager, StorageService storage,
        Environment env, long userId, BimLwV2FileSubmissionService.ExpectedSubmissionSource source, long storageId,
        String sourceMime) {
        var permissionRepo = new PermissionRepository(jdbc);
        var systemRoles = new SystemRoleApplicationService(new SystemRoleRepository(jdbc), null, null);
        ReflectionTestUtils.setField(systemRoles, "simpleProjectMembership", true);
        var auth = new ProjectAuthorizationApplicationService(permissionRepo, systemRoles, true);
        var windows = new BimLwV2TemporaryPreviewProperties();
        var policy = new BimLwV2TemporaryPreviewPolicy(windows, jdbc, permissionRepo, systemRoles,
            new JdbcAuthorizationMutationLockRepository(jdbc), auth, true);
        var route = new BimLwMacManualRoute(jdbc, manager, policy, windows, env);
        // The database fixture does not boot the host installer; its own slot is held by the caller.
        route.setLocalHostAvailability(() -> true);
        var repository = new BimLwV2PublicationRepository(jdbc, manager, new BimLwV2RolloutAdmissionRepository(jdbc));
        repository.setTemporaryPreview(policy);
        ReflectionTestUtils.setField(repository, "macManualRoute", route);
        var adoption = new BimLwV2ExistingModelAdoptionService(null, auth, new ControlledNasRepository(jdbc),
            new FileRevisionApplicationService(new FileRevisionRepository(jdbc), null), new RevisionObjectRepository(jdbc),
            new ModelIntegrationRepository(jdbc), Clock.systemUTC());
        adoption.setMacRoute(route);
        var normalizer = new JdbcBimLwV2IfcOnDemandNormalizationRepository(jdbc);
        normalizer.setTemporaryPreview(policy);
        var submission = new BimLwV2FileSubmissionService(adoption, repository,
            new EventApplicationService(new AssetEventRepository(jdbc), null),
            new AuditLogApplicationService(new AuditLogRepository(jdbc), new ObjectMapper()), new BimLwV2SubmissionProperties(), normalizer);
        submission.setMacRoute(route);
        String prefix = "delivery.bim-lw.mac-manual-route.";
        var queue = new BimLwMacPendingWorkRepository(jdbc, route, new BimLwMacPendingWorkRepository.Scope(
            source.projectId(), env.getRequiredProperty(prefix + "cohort-key"),
            env.getRequiredProperty(prefix + "cohort-version", Long.class), env.getRequiredProperty(prefix + "worker-build-id"),
            env.getRequiredProperty(prefix + "converter-version"), env.getRequiredProperty(prefix + "config-digest"), true));
        var admission = new MacLegacyIfcAdmission(route, storage, jdbc, submission, manager);
        return new Scenario(() -> admission.submit(userId, source, storageId, sourceMime),
            () -> admission.submit(999_999, source, storageId, sourceMime), () -> submission.submitExact(userId, source), queue,
            slot -> queue.next().flatMap(work -> repository.startExactPendingAttempt(
                new BimLwV2PublicationRepository.StartAttemptCommand(work.identity().jobId(), "IFC_OPEN_SOURCE",
                    env.getRequiredProperty(prefix + "worker-build-id"), env.getRequiredProperty(prefix + "converter-version"),
                    "fixture-provider", env.getRequiredProperty(prefix + "config-digest"), "a".repeat(64),
                    env.getRequiredProperty(prefix + "lease-owner"), 180),
                work.fence(), work.identity(), slot)));
    }

    public record Scenario(Runnable submit, Runnable unauthorized, Runnable replay, BimLwMacPendingWorkRepository queue,
        Function<BimLwV2AttemptOwnershipProbe, Optional<BimLwV2PublicationRepository.StartedAttempt>> claim) {}
}
