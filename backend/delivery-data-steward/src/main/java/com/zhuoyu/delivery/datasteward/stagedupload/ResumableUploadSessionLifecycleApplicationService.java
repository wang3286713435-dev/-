package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ResumableUploadSessionLifecycleApplicationService {

    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final ResumableUploadSessionRepository repository;
    private final Clock clock;

    public ResumableUploadSessionLifecycleApplicationService(
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        ResumableUploadSessionRepository repository,
        Clock clock
    ) {
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.repository = repository;
        this.clock = clock;
    }

    public String changeState(ChangeStateCommand command) {
        if (command == null || command.userId() == null || command.userId() <= 0
            || command.projectId() == null || command.projectId() <= 0
            || command.sessionId() == null || command.sessionId().isBlank()) {
            throw new BusinessException("UPLOAD_SESSION_REQUIRED", "上传会话所需参数不完整", HttpStatus.BAD_REQUEST);
        }
        if (command.action() == null || command.action().isBlank()) {
            throw new BusinessException("UPLOAD_SESSION_ACTION_INVALID", "上传会话操作无效", HttpStatus.BAD_REQUEST);
        }
        String requestedState = switch (command.action()) {
            case "PAUSE" -> "PAUSED";
            case "RESUME" -> "UPLOADING";
            case "CANCEL" -> "CANCELLED";
            default -> throw new BusinessException("UPLOAD_SESSION_ACTION_INVALID", "上传会话操作无效", HttpStatus.BAD_REQUEST);
        };
        projectAccess.requireAccessibleProject(command.userId(), command.projectId());
        authorization.requireAllowed(
            command.userId(), command.projectId(), FileAction.UPLOAD.permissionCode(), "PROJECT"
        );
        return repository.changeSessionState(
            command.projectId(), command.userId(), command.sessionId().trim(), requestedState, clock.instant()
        );
    }

    public record ChangeStateCommand(Long userId, Long projectId, String sessionId, String action) {
    }
}
