package com.zhuoyu.delivery.collaboration.session.application;

import com.zhuoyu.delivery.collaboration.session.repository.JdbcViewerSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectSessionInvalidationService {

    private final JdbcWorkspaceSessionRepository workspaceSessions;
    private final JdbcViewerSessionRepository viewerSessions;
    private final Clock clock;

    public ProjectSessionInvalidationService(
        JdbcWorkspaceSessionRepository workspaceSessions,
        JdbcViewerSessionRepository viewerSessions,
        Clock clock
    ) {
        this.workspaceSessions = workspaceSessions;
        this.viewerSessions = viewerSessions;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidateMember(Long projectId, Long memberId) {
        Instant now = clock.instant();
        workspaceSessions.revokeActiveForMember(projectId, memberId, now);
        viewerSessions.revokeActiveForMember(projectId, memberId, now);
    }
}
