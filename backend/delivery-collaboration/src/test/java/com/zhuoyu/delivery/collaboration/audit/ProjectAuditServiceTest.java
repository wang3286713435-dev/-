package com.zhuoyu.delivery.collaboration.audit;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

class ProjectAuditServiceTest {

    @Test
    void mapsFixedActionAndTargetEnumsToTheMinimalRepositoryEvent() {
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        ProjectAuditService service = new ProjectAuditService(repository);

        service.record(
            503L,
            7L,
            ProjectAuditService.Action.WEB_INVITATION_CREATE,
            ProjectAuditService.Target.WEB_INVITATION,
            91L
        );

        verify(repository).append(new ProjectAuditRepository.ProjectAuditEvent(
            503L,
            7L,
            "collaboration.web-invitation.create",
            "WEB_INVITATION",
            91L
        ));
    }
}
