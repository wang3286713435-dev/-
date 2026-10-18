package com.zhuoyu.delivery.visualization.application;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository.LightweightJobRecord;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService.RevisionPreviewSource;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class GlandarModelOutputAccessService {

    private final GlandarViewerSessionService sessions;
    private final LightweightJobRepository jobs;
    private final ProjectAccessApplicationService projectAccess;
    private final UserAccountRepository userAccounts;
    private final RevisionPreviewSourceService revisionSources;

    public GlandarModelOutputAccessService(
        GlandarViewerSessionService sessions,
        LightweightJobRepository jobs,
        ProjectAccessApplicationService projectAccess,
        UserAccountRepository userAccounts,
        RevisionPreviewSourceService revisionSources
    ) {
        this.sessions = sessions;
        this.jobs = jobs;
        this.projectAccess = projectAccess;
        this.userAccounts = userAccounts;
        this.revisionSources = revisionSources;
    }

    public IssuedModelOutput issue(Long userId, LightweightJobRecord job) {
        if (job == null) {
            throw forbidden();
        }
        try {
            projectAccess.requireAccessibleProject(userId, job.projectId());
        } catch (BusinessException exception) {
            throw forbidden();
        }
        if (!"READY".equals(job.status())
            || !Boolean.TRUE.equals(job.viewerAvailable())
            || job.lightweightName() == null
            || job.lightweightName().isBlank()
            || job.modelAccessAddress() == null
            || job.modelAccessAddress().isBlank()) {
            throw forbidden();
        }
        RevisionPreviewSource source = requireRevisionSource(job);
        var issued = sessions.issue(userId, job.projectId(), job.id(), job.lightweightName(),
            job.sourceRevisionId(), job.sourceObjectVersionId(), source == null ? null : source.checksum());
        String accessAddress = "/api/visualization-adapter/viewer-assets/"
            + issued.ticket() + "/root.glt";
        return new IssuedModelOutput(
            issued.ticket(), issued.expiresAt(), accessAddress
        );
    }

    public AuthorizedModelOutput authorizeTicket(String ticket) {
        var session = sessions.requireActive(ticket);
        requireActiveCompanyAccount(session.userId());
        try {
            projectAccess.requireAccessibleProject(session.userId(), session.projectId());
        } catch (BusinessException exception) {
            throw forbidden();
        }
        LightweightJobRecord job = requireReadyJob(
            session.projectId(), session.jobId(), session.lightweightName()
        );
        if (!Objects.equals(session.revisionId(), job.sourceRevisionId())
            || !Objects.equals(session.objectVersionId(), job.sourceObjectVersionId())) {
            throw forbidden();
        }
        RevisionPreviewSource source = requireRevisionSource(job);
        if (source != null && !Objects.equals(session.revisionChecksum(), source.checksum())) {
            throw forbidden();
        }
        return new AuthorizedModelOutput(
            session.userId(), job.projectId(), job.id(), job.lightweightName()
        );
    }

    private void requireActiveCompanyAccount(Long userId) {
        var account = userAccounts.findById(userId).orElseThrow(this::forbidden);
        if (!"ACTIVE".equalsIgnoreCase(account.status())
            || account.accountType() != UserAccountType.COMPANY) {
            throw forbidden();
        }
    }

    public AuthorizedModelOutput authorizeLegacy(
        AuthenticatedPrincipal principal,
        String lightweightName
    ) {
        if (principal == null || principal.currentProjectId() == null) {
            throw forbidden();
        }
        Long projectId = principal.currentProjectId();
        try {
            projectAccess.requireAccessibleProject(principal.userId(), projectId);
        } catch (BusinessException exception) {
            throw forbidden();
        }
        LightweightJobRecord job = jobs.findReadyByProjectAndLightweightName(projectId, lightweightName)
            .orElseThrow(this::forbidden);
        if (!Objects.equals(projectId, job.projectId())
            || !Objects.equals(lightweightName, job.lightweightName())
            || !"READY".equals(job.status())
            || !Boolean.TRUE.equals(job.viewerAvailable())) {
            throw forbidden();
        }
        requireRevisionSource(job);
        return new AuthorizedModelOutput(principal.userId(), projectId, job.id(), job.lightweightName());
    }

    private RevisionPreviewSource requireRevisionSource(LightweightJobRecord job) {
        if (job.sourceRevisionId() == null) {
            return null;
        }
        if (job.sourceObjectVersionId() == null) {
            throw forbidden();
        }
        try {
            return revisionSources.requireFixed(job.projectId(), job.fileId(),
                job.sourceRevisionId(), job.sourceObjectVersionId());
        } catch (BusinessException exception) {
            throw forbidden();
        }
    }

    private LightweightJobRecord requireReadyJob(Long projectId, Long jobId, String lightweightName) {
        LightweightJobRecord job = jobs.findById(projectId, jobId)
            .orElseThrow(this::forbidden);
        if (!"READY".equals(job.status())
            || !Boolean.TRUE.equals(job.viewerAvailable())
            || !Objects.equals(lightweightName, job.lightweightName())
            || job.modelAccessAddress() == null
            || job.modelAccessAddress().isBlank()) {
            throw forbidden();
        }
        return job;
    }

    private BusinessException forbidden() {
        return new BusinessException(
            "GLANDAR_MODEL_OUTPUT_FORBIDDEN",
            "当前模型资源不可访问",
            HttpStatus.FORBIDDEN
        );
    }

    public record AuthorizedModelOutput(
        Long userId,
        Long projectId,
        Long jobId,
        String lightweightName
    ) {
    }

    public record IssuedModelOutput(
        String ticket,
        Instant expiresAt,
        String modelAccessAddress
    ) {
    }
}
