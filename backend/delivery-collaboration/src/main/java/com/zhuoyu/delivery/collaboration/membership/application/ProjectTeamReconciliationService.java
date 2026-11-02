package com.zhuoyu.delivery.collaboration.membership.application;

import static com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.Action.MEMBER_DISABLE;
import static com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.Action.MEMBER_ROLES_REPLACE;
import static com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.Target.PROJECT_MEMBER;

import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService;
import com.zhuoyu.delivery.collaboration.audit.ProjectAuditService.ChangeDetails;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectRole;
import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.application.CoreProjectRoleMapper;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.gateway.CoreProjectMembershipSource.CoreProjectMemberRole;
import com.zhuoyu.delivery.collaboration.project.repository.ProjectSpaceRepository;
import com.zhuoyu.delivery.collaboration.session.application.ProjectSessionInvalidationService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectTeamReconciliationService {

    private static final String SYSTEM_SOURCE = "SYSTEM_RECONCILIATION";

    private final ProjectSpaceRepository projectSpaceRepository;
    private final CoreProjectMembershipSource coreProjectMembershipSource;
    private final ProjectMembershipRepository projectMembershipRepository;
    private final ProjectRoleRepository projectRoleRepository;
    private final CoreProjectRoleMapper coreProjectRoleMapper;
    private final ProjectAuditService projectAuditService;
    private final ProjectSessionInvalidationService sessionInvalidationService;

    public ProjectTeamReconciliationService(
        ProjectSpaceRepository projectSpaceRepository,
        CoreProjectMembershipSource coreProjectMembershipSource,
        ProjectMembershipRepository projectMembershipRepository,
        ProjectRoleRepository projectRoleRepository,
        CoreProjectRoleMapper coreProjectRoleMapper,
        ProjectAuditService projectAuditService,
        ProjectSessionInvalidationService sessionInvalidationService
    ) {
        this.projectSpaceRepository = projectSpaceRepository;
        this.coreProjectMembershipSource = coreProjectMembershipSource;
        this.projectMembershipRepository = projectMembershipRepository;
        this.projectRoleRepository = projectRoleRepository;
        this.coreProjectRoleMapper = coreProjectRoleMapper;
        this.projectAuditService = projectAuditService;
        this.sessionInvalidationService = sessionInvalidationService;
    }

    @Transactional
    public MemberReconciliationResult reconcileMember(Long projectId, Long userId) {
        return reconcileMemberInCurrentTransaction(projectId, userId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public MemberReconciliationResult reconcileMemberCommitted(Long projectId, Long userId) {
        return reconcileMemberInCurrentTransaction(projectId, userId);
    }

    private MemberReconciliationResult reconcileMemberInCurrentTransaction(Long projectId, Long userId) {
        coreProjectMembershipSource.lockProjectForShare(projectId);
        ProjectSpace space = projectSpaceRepository.findByProjectIdForUpdate(projectId)
            .orElseThrow(() -> new IllegalStateException("项目协同空间不存在"));
        List<CoreProjectMemberRole> lockedCoreRoles =
            coreProjectMembershipSource.lockActiveProjectMembersInOrder(
                projectId,
                List.of(userId)
            );
        List<String> coreRoleCodes = lockedCoreRoles.stream()
            .map(CoreProjectMemberRole::roleCode)
            .toList();
        var existing = projectMembershipRepository.findInternalByProjectAndUserForUpdate(projectId, userId);
        return reconcileLocked(space, userId, coreRoleCodes, existing);
    }

    @Transactional
    public ProjectReconciliationResult reconcileProject(Long projectId) {
        coreProjectMembershipSource.lockProjectForUpdate(projectId);
        ProjectSpace space = projectSpaceRepository.findByProjectIdForUpdate(projectId)
            .orElseThrow(() -> new IllegalStateException("项目协同空间不存在"));
        List<CoreProjectMemberRole> lockedCoreRoles =
            coreProjectMembershipSource.lockAllProjectMembersInOrder(projectId);
        Map<Long, List<String>> authoritativeRoles = groupCoreRoles(lockedCoreRoles);
        List<ProjectMembership> internalMembers = projectMembershipRepository
            .findInternalByProjectForUpdate(projectId)
            .stream()
            .sorted(Comparator.comparing(ProjectMembership::id))
            .toList();
        Set<Long> reconciledUserIds = new HashSet<>();
        var accumulator = new ReconciliationAccumulator(authoritativeRoles.size());
        for (ProjectMembership member : internalMembers) {
            List<String> coreRoleCodes = authoritativeRoles.getOrDefault(member.userId(), List.of());
            accumulator.accept(reconcileLocked(
                space,
                member.userId(),
                coreRoleCodes,
                Optional.of(member)
            ));
            reconciledUserIds.add(member.userId());
        }
        authoritativeRoles.forEach((userId, coreRoleCodes) -> {
            if (!reconciledUserIds.contains(userId)) {
                accumulator.accept(reconcileLocked(space, userId, coreRoleCodes, Optional.empty()));
            }
        });
        return accumulator.result();
    }

    private MemberReconciliationResult reconcileLocked(
        ProjectSpace space,
        Long userId,
        List<String> coreRoleCodes,
        Optional<ProjectMembership> existing
    ) {
        Long projectId = space.projectId();
        if (coreRoleCodes.isEmpty()) {
            if (existing.isPresent() && existing.orElseThrow().isActive()) {
                ProjectMembership member = existing.orElseThrow();
                List<ProjectRole> roles = projectRoleRepository.findActiveForMemberForUpdate(
                    projectId,
                    member.id()
                );
                return disableRevokedMember(projectId, member, roles);
            }
            return new MemberReconciliationResult(
                existing.map(ProjectMembership::id).orElse(null),
                existing.isPresent() ? Outcome.UNCHANGED : Outcome.ABSENT,
                false
            );
        }
        if (existing.isPresent()) {
            ProjectMembership member = existing.orElseThrow();
            List<ProjectRole> roles = projectRoleRepository.findActiveForMemberForUpdate(projectId, member.id());
            CoreProjectRoleMapper.Mapping mapping = coreProjectRoleMapper.map(coreRoleCodes);
            boolean hasOwner = roles.stream()
                .anyMatch(role -> role.code().equals(SystemRoleCode.PROJECT_OWNER.code()));
            if (!member.isActive()) {
                return restoreMember(space, member, roles, coreRoleCodes, mapping);
            }
            if (mapping.projectAdmin() && !hasOwner) {
                return addProjectOwner(space, member, roles);
            }
            if (!mapping.projectAdmin() && hasOwner) {
                return removeProjectOwner(space, member, roles, mapping);
            }
            if(member.memberType()==ProjectMembership.MemberType.INTERNAL && member.authVersion()==1
                && mapping.defaultRole()!=SystemRoleCode.OBSERVER && mapping.unknownRoleCodes().isEmpty()
                && roles.size()==1 && roles.getFirst().type()==ProjectRole.Type.SYSTEM
                && SystemRoleCode.OBSERVER.code().equals(roles.getFirst().code())
                && projectAuditService.provesUntouchedAutomaticObserver(projectId,member.id(),coreRoleCodes)) {
                return alignProvenAutomaticFallback(space,member,mapping);
            }
            return new MemberReconciliationResult(member.id(), Outcome.UNCHANGED, false);
        }

        CoreProjectRoleMapper.Mapping mapping = coreProjectRoleMapper.map(coreRoleCodes);
        ProjectMembership created = projectMembershipRepository.upsertActiveInternal(
            projectId,
            userId,
            space.initializedBy()
        );
        projectRoleRepository.findActiveForMemberForUpdate(projectId, created.id());
        ProjectRole defaultRole = projectRoleRepository.requireByCode(
            projectId,
            mapping.defaultRole().code()
        );
        projectRoleRepository.assignIfAbsent(
            projectId,
            created.id(),
            defaultRole.id(),
            space.initializedBy()
        );
        projectAuditService.record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            created.id(),
            new ChangeDetails(
                Map.of("status", "ABSENT", "roles", List.of()),
                Map.of("status", "ACTIVE", "roles", List.of(mapping.defaultRole().code())),
                "INTERNAL_MEMBER_CREATED",
                SYSTEM_SOURCE
            )
        );
        recordUnknownRoleFallback(projectId, created.id(), coreRoleCodes, mapping);
        return new MemberReconciliationResult(created.id(), Outcome.CREATED, false);
    }

    private MemberReconciliationResult alignProvenAutomaticFallback(ProjectSpace space,ProjectMembership member,
        CoreProjectRoleMapper.Mapping mapping) {
        var role=projectRoleRepository.requireByCode(space.projectId(),mapping.defaultRole().code());
        projectRoleRepository.replaceAssignments(space.projectId(),member.id(),List.of(role.id()),space.initializedBy());
        requireAuthorizationIncrement(space.projectId(),member.id());
        sessionInvalidationService.invalidateMember(space.projectId(),member.id());
        projectAuditService.record(space.projectId(),null,MEMBER_ROLES_REPLACE,PROJECT_MEMBER,member.id(),
            new ChangeDetails(Map.of("roles",List.of("OBSERVER")),Map.of("roles",List.of(role.code())),
                "CANONICAL_CORE_ROLE_REALIGNED",SYSTEM_SOURCE));
        return new MemberReconciliationResult(member.id(),Outcome.DEFAULT_ROLE_ALIGNED,true);
    }

    private static Map<Long, List<String>> groupCoreRoles(List<CoreProjectMemberRole> sourceRoles) {
        Map<Long, List<String>> grouped = new TreeMap<>();
        for (CoreProjectMemberRole sourceRole : sourceRoles) {
            grouped.computeIfAbsent(sourceRole.userId(), ignored -> new ArrayList<>())
                .add(sourceRole.roleCode());
        }
        grouped.replaceAll((ignored, roles) -> List.copyOf(roles));
        return grouped;
    }

    private MemberReconciliationResult restoreMember(
        ProjectSpace space,
        ProjectMembership member,
        List<ProjectRole> currentRoles,
        List<String> coreRoleCodes,
        CoreProjectRoleMapper.Mapping mapping
    ) {
        Long projectId = space.projectId();
        if (!projectMembershipRepository.reactivateInternal(
            projectId,
            member.id(),
            space.initializedBy()
        )) {
            throw new IllegalStateException("项目成员恢复失败");
        }
        ProjectRole defaultRole = projectRoleRepository.requireByCode(
            projectId,
            mapping.defaultRole().code()
        );
        projectRoleRepository.replaceAssignments(
            projectId,
            member.id(),
            List.of(defaultRole.id()),
            space.initializedBy()
        );
        sessionInvalidationService.invalidateMember(projectId, member.id());
        projectAuditService.record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "DISABLED", "roles", roleCodes(currentRoles)),
                Map.of("status", "ACTIVE", "roles", List.of(defaultRole.code())),
                "CORE_ACCESS_RESTORED",
                SYSTEM_SOURCE
            )
        );
        recordUnknownRoleFallback(projectId, member.id(), coreRoleCodes, mapping);
        return new MemberReconciliationResult(member.id(), Outcome.RESTORED, true);
    }

    private MemberReconciliationResult disableRevokedMember(
        Long projectId,
        ProjectMembership member,
        List<ProjectRole> currentRoles
    ) {
        if (!projectMembershipRepository.disable(projectId, member.id())) {
            throw new IllegalStateException("项目成员停用失败");
        }
        sessionInvalidationService.invalidateMember(projectId, member.id());
        List<String> roles = roleCodes(currentRoles);
        projectAuditService.record(
            projectId,
            null,
            MEMBER_DISABLE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "ACTIVE", "roles", roles),
                Map.of("status", "DISABLED", "roles", roles),
                "CORE_ACCESS_REVOKED",
                SYSTEM_SOURCE
            )
        );
        return new MemberReconciliationResult(member.id(), Outcome.DISABLED, true);
    }

    private MemberReconciliationResult addProjectOwner(
        ProjectSpace space,
        ProjectMembership member,
        List<ProjectRole> currentRoles
    ) {
        Long projectId = space.projectId();
        ProjectRole owner = projectRoleRepository.requireByCode(
            projectId,
            SystemRoleCode.PROJECT_OWNER.code()
        );
        projectRoleRepository.assignIfAbsent(
            projectId,
            member.id(),
            owner.id(),
            space.initializedBy()
        );
        requireAuthorizationIncrement(projectId, member.id());
        sessionInvalidationService.invalidateMember(projectId, member.id());
        List<String> beforeRoles = roleCodes(currentRoles);
        var afterRoles = new ArrayList<>(beforeRoles);
        afterRoles.add(owner.code());
        projectAuditService.record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "ACTIVE", "roles", beforeRoles),
                Map.of("status", "ACTIVE", "roles", List.copyOf(afterRoles)),
                "PROJECT_OWNER_ALIGNED",
                SYSTEM_SOURCE
            )
        );
        return new MemberReconciliationResult(member.id(), Outcome.OWNER_ALIGNED, true);
    }

    private MemberReconciliationResult removeProjectOwner(
        ProjectSpace space,
        ProjectMembership member,
        List<ProjectRole> currentRoles,
        CoreProjectRoleMapper.Mapping mapping
    ) {
        Long projectId = space.projectId();
        ProjectRole owner = currentRoles.stream()
            .filter(role -> role.code().equals(SystemRoleCode.PROJECT_OWNER.code()))
            .findFirst()
            .orElseThrow();
        if (!projectRoleRepository.removeAssignment(projectId, member.id(), owner.id())) {
            throw new IllegalStateException("项目负责人角色移除失败");
        }
        requireAuthorizationIncrement(projectId, member.id());
        sessionInvalidationService.invalidateMember(projectId, member.id());
        List<String> beforeRoles = roleCodes(currentRoles);
        var afterRoles = new ArrayList<>(currentRoles.stream()
            .filter(role -> !role.code().equals(SystemRoleCode.PROJECT_OWNER.code()))
            .map(ProjectRole::code)
            .toList());
        if (afterRoles.isEmpty()) {
            ProjectRole defaultRole = projectRoleRepository.requireByCode(
                projectId,
                mapping.defaultRole().code()
            );
            projectRoleRepository.assignIfAbsent(
                projectId,
                member.id(),
                defaultRole.id(),
                space.initializedBy()
            );
            afterRoles.add(defaultRole.code());
        }
        projectAuditService.record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            member.id(),
            new ChangeDetails(
                Map.of("status", "ACTIVE", "roles", beforeRoles),
                Map.of("status", "ACTIVE", "roles", List.copyOf(afterRoles)),
                "PROJECT_OWNER_ALIGNED",
                SYSTEM_SOURCE
            )
        );
        return new MemberReconciliationResult(member.id(), Outcome.OWNER_ALIGNED, true);
    }

    private void requireAuthorizationIncrement(Long projectId, Long memberId) {
        if (!projectMembershipRepository.incrementAuthVersion(projectId, memberId)) {
            throw new IllegalStateException("项目成员授权版本更新失败");
        }
    }

    private static List<String> roleCodes(List<ProjectRole> roles) {
        return roles.stream().map(ProjectRole::code).toList();
    }

    private void recordUnknownRoleFallback(
        Long projectId,
        Long memberId,
        List<String> coreRoleCodes,
        CoreProjectRoleMapper.Mapping mapping
    ) {
        if (mapping.unknownRoleCodes().isEmpty()) {
            return;
        }
        projectAuditService.record(
            projectId,
            null,
            MEMBER_ROLES_REPLACE,
            PROJECT_MEMBER,
            memberId,
            new ChangeDetails(
                Map.of("coreRoleCodes", List.copyOf(coreRoleCodes)),
                Map.of(
                    "mappedRole", mapping.defaultRole().code(),
                    "unknownRoleCodes", mapping.unknownRoleCodes()
                ),
                "UNKNOWN_CORE_ROLE",
                SYSTEM_SOURCE
            )
        );
    }

    public enum Outcome {
        CREATED,
        UNCHANGED,
        OWNER_ALIGNED,
        DEFAULT_ROLE_ALIGNED,
        DISABLED,
        RESTORED,
        ABSENT
    }

    public record MemberReconciliationResult(
        Long memberId,
        Outcome outcome,
        boolean authorizationChanged
    ) {
    }

    public record ProjectReconciliationResult(
        int authoritativeMemberCount,
        int createdCount,
        int disabledCount,
        int restoredCount,
        int ownerAlignedCount,
        boolean authorizationChanged
    ) {
    }

    private static final class ReconciliationAccumulator {

        private final int authoritativeMemberCount;
        private int createdCount;
        private int disabledCount;
        private int restoredCount;
        private int ownerAlignedCount;
        private boolean authorizationChanged;

        private ReconciliationAccumulator(int authoritativeMemberCount) {
            this.authoritativeMemberCount = authoritativeMemberCount;
        }

        private void accept(MemberReconciliationResult memberResult) {
            switch (memberResult.outcome()) {
                case CREATED -> createdCount++;
                case DISABLED -> disabledCount++;
                case RESTORED -> restoredCount++;
                case OWNER_ALIGNED -> ownerAlignedCount++;
                case UNCHANGED, ABSENT -> {
                    // No summary counter is needed for unchanged members.
                }
            }
            authorizationChanged |= memberResult.authorizationChanged();
        }

        private ProjectReconciliationResult result() {
            return new ProjectReconciliationResult(
                authoritativeMemberCount,
                createdCount,
                disabledCount,
                restoredCount,
                ownerAlignedCount,
                authorizationChanged
            );
        }
    }
}
