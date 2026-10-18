package com.zhuoyu.delivery.mobile.project;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.PermissionApplicationService;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileProjectDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.ProjectEntryDto;
import com.zhuoyu.delivery.mobile.auth.MobileSessionService;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class MobileProjectApplicationService {

    private final ProjectAccessApplicationService projects;
    private final PermissionApplicationService permissions;
    private final MobileSessionService sessions;
    private final Clock clock;

    public MobileProjectApplicationService(
        ProjectAccessApplicationService projects,
        PermissionApplicationService permissions,
        MobileSessionService sessions,
        Clock clock
    ) {
        this.projects = projects;
        this.permissions = permissions;
        this.sessions = sessions;
        this.clock = clock;
    }

    public List<MobileProjectDto> list(Long userId) {
        Map<Long, ProjectAccumulator> grouped = new LinkedHashMap<>();
        for (AccessibleProject project : projects.listAccessibleProjects(userId)) {
            grouped.computeIfAbsent(project.id(), ignored -> new ProjectAccumulator(project))
                .roles.add(project.roleCode());
        }
        List<MobileProjectDto> result = new ArrayList<>();
        for (ProjectAccumulator value : grouped.values()) {
            AccessibleProject project = value.project;
            result.add(new MobileProjectDto(
                project.id(),
                project.code(),
                project.name(),
                List.copyOf(value.roles),
                distinct(permissions.listPermissionCodes(userId, project.id()))
            ));
        }
        return List.copyOf(result);
    }

    public ProjectEntryDto enter(Long sessionId, Long userId, Long projectId) {
        MobileProjectDto project = list(userId).stream()
            .filter(candidate -> candidate.projectId().equals(projectId))
            .findFirst()
            .orElseGet(() -> {
                projects.requireAccessibleProject(userId, projectId);
                throw new IllegalStateException("accessible project aggregation lost project");
            });
        sessions.enterProject(sessionId, userId, projectId);
        return new ProjectEntryDto(
            project.projectId(),
            project.projectCode(),
            project.projectName(),
            project.roleCodes(),
            project.permissions(),
            clock.instant()
        );
    }

    private List<String> distinct(List<String> values) {
        return List.copyOf(new LinkedHashSet<>(values));
    }

    private static final class ProjectAccumulator {
        private final AccessibleProject project;
        private final LinkedHashSet<String> roles = new LinkedHashSet<>();

        private ProjectAccumulator(AccessibleProject project) {
            this.project = project;
        }
    }
}
