package com.zhuoyu.delivery.collaboration.audit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectAuditService {

    private final ProjectAuditRepository repository;

    public ProjectAuditService(ProjectAuditRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Long projectId, Long actorUserId, Action action, Target target, Long targetId) {
        repository.append(new ProjectAuditRepository.ProjectAuditEvent(
            projectId,
            actorUserId,
            action.code,
            target.name(),
            targetId
        ));
    }

    public enum Action {
        WEB_INVITATION_CREATE("collaboration.web-invitation.create"),
        WEB_INVITATION_ACTIVATE("collaboration.web-invitation.activate"),
        WEB_INVITATION_REVOKE("collaboration.web-invitation.revoke"),
        MEMBER_ROLES_REPLACE("collaboration.team.member-roles.replace"),
        CUSTOM_ROLE_CREATE("collaboration.team.custom-role.create"),
        MEMBER_DISABLE("collaboration.team.member.disable"),
        VIEWER_SESSION_CREATE("collaboration.viewer.session.create");

        private final String code;

        Action(String code) {
            this.code = code;
        }
    }

    public enum Target {
        WEB_INVITATION,
        PROJECT_MEMBER,
        PROJECT_ROLE,
        MODEL_JOB
    }
}
