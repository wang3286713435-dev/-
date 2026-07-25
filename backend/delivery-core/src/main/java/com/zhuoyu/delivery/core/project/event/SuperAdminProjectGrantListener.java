package com.zhuoyu.delivery.core.project.event;

import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class SuperAdminProjectGrantListener {

    private final SystemRoleApplicationService systemRoles;

    public SuperAdminProjectGrantListener(SystemRoleApplicationService systemRoles) {
        this.systemRoles = systemRoles;
    }

    @EventListener
    public void onProjectCreated(CoreProjectCreatedEvent event) {
        systemRoles.grantActiveSuperAdminsToProject(event.projectId(), event.operatorId());
    }
}
