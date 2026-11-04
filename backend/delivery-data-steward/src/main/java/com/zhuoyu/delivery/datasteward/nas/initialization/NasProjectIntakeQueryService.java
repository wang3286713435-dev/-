package com.zhuoyu.delivery.datasteward.nas.initialization;

import static com.zhuoyu.delivery.datasteward.nas.initialization.NasInitializationRepository.conflict;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectInitializationCurrent;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectInitializationBatch;
import com.zhuoyu.delivery.shared.contract.nas.NasProjectInitializationSummary;
import java.util.List;
import java.util.HashSet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NasProjectIntakeQueryService {
    private final NasInitializationRepository repository;
    private final ProjectAccessApplicationService projects;
    private final SystemRoleApplicationService roles;
    private final boolean enabled;

    public NasProjectIntakeQueryService(NasInitializationRepository repository,
        ProjectAccessApplicationService projects, SystemRoleApplicationService roles,
        @Value("${delivery.nas.initialization.enabled:false}") boolean enabled) {
        this.repository = repository;
        this.projects = projects;
        this.roles = roles;
        this.enabled = enabled;
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public NasProjectInitializationCurrent current(long actor, long projectId) {
        if (actor < 1 || projectId < 1) throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        if (!enabled) throw conflict("NAS_INITIALIZATION_DISABLED", HttpStatus.SERVICE_UNAVAILABLE);
        projects.requireAccessibleProject(actor, projectId);
        boolean management = roles.isSuperAdmin(actor);
        var root = repository.findRootByProject(projectId);
        var run = root == null || root.latestGeneration() == 0 ? null : repository.currentRun(root);
        // Recheck after reading so a revoked member cannot receive a cached task snapshot.
        projects.requireAccessibleProject(actor, projectId);
        if (run != null && !management) run = readOnly(run);
        return new NasProjectInitializationCurrent(root == null ? null : root.handle(), run, management);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public NasProjectInitializationBatch batch(long actor, List<Long> projectIds) {
        if (actor < 1 || projectIds == null || projectIds.isEmpty() || projectIds.size() > 50
            || projectIds.stream().anyMatch(id -> id == null || id < 1)
            || new HashSet<>(projectIds).size() != projectIds.size()) {
            throw conflict("NAS_INITIALIZATION_REQUEST_INVALID", HttpStatus.BAD_REQUEST);
        }
        if (!enabled) throw conflict("NAS_INITIALIZATION_DISABLED", HttpStatus.SERVICE_UNAVAILABLE);
        List<Long> requested = List.copyOf(projectIds);
        requested.forEach(project -> projects.requireAccessibleProject(actor, project));
        boolean management = roles.isSuperAdmin(actor);
        var roots = repository.findRootsByProjects(requested);
        var runs = repository.currentRuns(roots);
        var rootById = roots.stream().collect(java.util.stream.Collectors.toMap(NasInitializationRepository.Root::projectId,
            java.util.function.Function.identity()));
        var items = requested.stream().map(project -> {
            var root = rootById.get(project);
            var run = runs.get(project);
            return new NasProjectInitializationSummary(project, root == null ? null : root.handle(),
                run == null || management ? run : readOnly(run), management);
        }).toList();
        requested.forEach(project -> projects.requireAccessibleProject(actor, project));
        return new NasProjectInitializationBatch(items);
    }

    private static NasInitializationRun readOnly(NasInitializationRun run) {
        return new NasInitializationRun(run.projectHandle(), run.runHandle(), run.generation(), run.rowVersion(),
            run.mode(), run.status(), run.phase(), run.progress(), run.updatedAt(), false, false, false, false, run.projectNavigationPath(),
            run.deferred()==null?null:run.deferred().withoutAdministration());
    }
}
