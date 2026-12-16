package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.InputStream;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class UnifiedFileCommandService {

    private final WorkspaceAccessService workspaceAccess;
    private final UnifiedFileCommandGateway gateway;
    private TemporaryIfcIntranetGuard temporaryIfcIntranetGuard;

    public UnifiedFileCommandService(
        WorkspaceAccessService workspaceAccess,
        UnifiedFileCommandGateway gateway
    ) {
        this.workspaceAccess = workspaceAccess;
        this.gateway = gateway;
    }

    @Autowired(required = false)
    public void setTemporaryIfcIntranetGuard(TemporaryIfcIntranetGuard temporaryIfcIntranetGuard) {
        this.temporaryIfcIntranetGuard = temporaryIfcIntranetGuard;
    }

    public UnifiedFileCommandDtos.CommandResult createDirectory(
        Long projectId,
        String token,
        String idempotencyKey,
        UnifiedFileCommandDtos.CreateDirectoryRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.CREATE_DIR);
        return validate(context, gateway.createDirectory(
            context.userId(), projectId, requireIdempotencyKey(idempotencyKey), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult renameDirectory(
        Long projectId,
        String token,
        String directoryId,
        UnifiedFileCommandDtos.RenameRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.RENAME);
        return validate(context, gateway.renameDirectory(
            context.userId(), projectId, requireOpaque(directoryId), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult moveDirectory(
        Long projectId,
        String token,
        String directoryId,
        UnifiedFileCommandDtos.MoveRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.MOVE);
        return validate(context, gateway.moveDirectory(
            context.userId(), projectId, requireOpaque(directoryId), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult trashDirectory(
        Long projectId,
        String token,
        String directoryId,
        UnifiedFileCommandDtos.TrashRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.TRASH);
        return validate(context, gateway.trashDirectory(
            context.userId(), projectId, requireOpaque(directoryId), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult renameFile(
        Long projectId,
        String token,
        String fileId,
        UnifiedFileCommandDtos.RenameRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.RENAME);
        return validate(context, gateway.renameFile(
            context.userId(), projectId, requireOpaque(fileId), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult moveFile(
        Long projectId,
        String token,
        String fileId,
        UnifiedFileCommandDtos.MoveRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.MOVE);
        return validate(context, gateway.moveFile(
            context.userId(), projectId, requireOpaque(fileId), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult copyFile(
        Long projectId,
        String token,
        String fileId,
        String idempotencyKey,
        UnifiedFileCommandDtos.CopyFileRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.COPY);
        return validate(context, gateway.copyFile(
            context.userId(), projectId, requireOpaque(fileId),
            requireIdempotencyKey(idempotencyKey), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult trashFile(
        Long projectId,
        String token,
        String fileId,
        UnifiedFileCommandDtos.TrashRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.TRASH);
        return validate(context, gateway.trashFile(
            context.userId(), projectId, requireOpaque(fileId), request
        ));
    }

    public UnifiedFileCommandDtos.TrashPage trash(
        Long projectId,
        String token,
        String cursor,
        int limit
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.RESTORE);
        UnifiedFileCommandDtos.TrashPage result = gateway.trash(
            context.userId(), projectId, cursor, normalizeLimit(limit)
        );
        if (result == null || result.items() == null) {
            throw resourceNotFound();
        }
        return result;
    }

    public UnifiedFileCommandDtos.CommandResult restore(
        Long projectId,
        String token,
        String trashEntryId,
        UnifiedFileCommandDtos.RestoreRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.RESTORE);
        return validate(context, gateway.restore(
            context.userId(), projectId, requireOpaque(trashEntryId), request
        ));
    }

    public UnifiedFileCommandDtos.UploadSession prepareUpload(
        Long projectId,
        String token,
        String idempotencyKey,
        UnifiedFileCommandDtos.PrepareUploadRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.UPLOAD);
        return validateUpload(context, gateway.prepareUpload(
            context.userId(), projectId, requireIdempotencyKey(idempotencyKey), request
        ));
    }

    public UnifiedFileCommandDtos.UploadPart storeUploadPart(
        Long projectId,
        String token,
        String sessionId,
        int entryOrdinal,
        int partNumber,
        String checksum,
        String contentType,
        long contentLength,
        InputStream content
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.UPLOAD);
        String safeSessionId = requireOpaque(sessionId);
        if (temporaryIfcIntranetGuard != null) {
            temporaryIfcIntranetGuard.requireAllowedOnPublicRoute(projectId, safeSessionId, entryOrdinal);
        }
        return gateway.storeUploadPart(
            context.userId(), projectId, safeSessionId, entryOrdinal, partNumber,
            checksum, contentType, contentLength, Objects.requireNonNull(content)
        );
    }

    public UnifiedFileCommandDtos.UploadSession uploadSession(
        Long projectId,
        String token,
        String sessionId
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.UPLOAD);
        return validateUpload(context, gateway.uploadSession(
            context.userId(), projectId, requireOpaque(sessionId)
        ));
    }

    public UnifiedFileCommandDtos.UploadEntry finalizeUploadEntry(
        Long projectId,
        String token,
        String sessionId,
        int entryOrdinal
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.UPLOAD);
        return gateway.finalizeUploadEntry(
            context.userId(), projectId, requireOpaque(sessionId), entryOrdinal
        );
    }

    public UnifiedFileCommandDtos.UploadEntry resolveUploadConflict(
        Long projectId,
        String token,
        String sessionId,
        int entryOrdinal,
        UnifiedFileCommandDtos.ConflictDecisionRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.UPLOAD);
        return gateway.resolveUploadConflict(
            context.userId(), projectId, requireOpaque(sessionId), entryOrdinal, request
        );
    }

    public UnifiedFileCommandDtos.UploadSession changeUploadState(
        Long projectId,
        String token,
        String sessionId,
        String action
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.UPLOAD);
        return validateUpload(context, gateway.changeUploadState(
            context.userId(), projectId, requireOpaque(sessionId), action
        ));
    }

    public UnifiedFileCommandDtos.ProjectChanges changes(
        Long projectId,
        String token,
        String afterCursor,
        int limit
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId, token, permission(FileAction.VIEW)
        );
        return gateway.changes(context.userId(), projectId, afterCursor, normalizeLimit(limit));
    }

    public UnifiedFileCommandDtos.FileVersionPage versions(
        Long projectId,
        String token,
        String fileId
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.VIEW);
        UnifiedFileCommandDtos.FileVersionPage result = gateway.versions(
            context.userId(), projectId, requireOpaque(fileId)
        );
        if (result == null || result.projectId() == null || result.fileId() == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(result.projectId()));
        return result;
    }

    public UnifiedFileCommandDtos.UploadSession prepareVersionUpload(
        Long projectId,
        String token,
        String fileId,
        String idempotencyKey,
        UnifiedFileCommandDtos.PrepareVersionUploadRequest request
    ) {
        WorkspaceAccessContext context = commandContext(
            projectId, token, FileAction.UPLOAD_VERSION
        );
        return validateUpload(context, gateway.prepareVersionUpload(
            context.userId(), projectId, requireOpaque(fileId),
            requireIdempotencyKey(idempotencyKey), request
        ));
    }

    public UnifiedFileCommandDtos.CommandResult switchCurrentVersion(
        Long projectId,
        String token,
        String fileId,
        String revisionId,
        UnifiedFileCommandDtos.SwitchCurrentVersionRequest request
    ) {
        WorkspaceAccessContext context = commandContext(
            projectId, token, FileAction.SWITCH_CURRENT
        );
        return validate(context, gateway.switchCurrentVersion(
            context.userId(), projectId, requireOpaque(fileId),
            requireOpaque(revisionId), request
        ));
    }

    public UnifiedFileCommandDtos.FileTask copyDirectory(
        Long projectId,
        String token,
        String directoryId,
        String idempotencyKey,
        UnifiedFileCommandDtos.DirectoryCopyRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.COPY);
        return validateTask(context, gateway.copyDirectory(
            context.userId(), projectId, requireOpaque(directoryId),
            requireIdempotencyKey(idempotencyKey), request
        ));
    }

    public UnifiedFileCommandDtos.BatchCommandResult batch(
        Long projectId,
        String token,
        String idempotencyKey,
        UnifiedFileCommandDtos.BatchCommandRequest request
    ) {
        FileAction action = batchAction(request == null ? null : request.action());
        WorkspaceAccessContext context = commandContext(projectId, token, action);
        UnifiedFileCommandDtos.BatchCommandResult result = gateway.batch(
            context.userId(), projectId, requireIdempotencyKey(idempotencyKey), request
        );
        if (result == null || result.projectId() == null || result.items() == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(result.projectId()));
        return result;
    }

    public UnifiedFileCommandDtos.FileTask prepareZip(
        Long projectId,
        String token,
        String idempotencyKey,
        UnifiedFileCommandDtos.ZipPrepareRequest request
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.ZIP);
        return validateTask(context, gateway.prepareZip(
            context.userId(), projectId, requireIdempotencyKey(idempotencyKey), request
        ));
    }

    public UnifiedFileCommandDtos.FileTask task(
        Long projectId,
        String token,
        String taskId
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.VIEW);
        return validateTask(context, gateway.task(
            context.userId(), projectId, requireOpaque(taskId)
        ));
    }

    public UnifiedFileCommandDtos.FileTask cancelTask(
        Long projectId,
        String token,
        String taskId,
        UnifiedFileCommandDtos.CancelTaskRequest request
    ) {
        WorkspaceAccessContext visible = commandContext(projectId, token, FileAction.VIEW);
        FileAction requiredAction = gateway.requiredActionForTask(
            visible.userId(), projectId, requireOpaque(taskId)
        );
        WorkspaceAccessContext context = commandContext(projectId, token, requiredAction);
        return validateTask(context, gateway.cancelTask(
            context.userId(), projectId, requireOpaque(taskId), request
        ));
    }

    public UnifiedFileCommandDtos.ZipDownloadTicket zipDownloadTicket(
        Long projectId,
        String token,
        String taskId
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.ZIP);
        UnifiedFileCommandDtos.ZipDownloadTicket result = gateway.zipDownloadTicket(
            context.userId(), projectId, requireOpaque(taskId)
        );
        if (result == null || result.projectId() == null || result.zipTaskId() == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(result.projectId()));
        return result;
    }

    public UnifiedFileCommandGateway.ZipContent openZipContent(
        Long projectId,
        String token,
        String ticket,
        String rangeHeader
    ) {
        WorkspaceAccessContext context = commandContext(projectId, token, FileAction.ZIP);
        workspaceAccess.requireResourceProject(context, projectId);
        UnifiedFileCommandGateway.ZipContent content = gateway.openZipContent(
            context.userId(), projectId, requireOpaque(ticket), rangeHeader
        );
        if (content == null || content.resource() == null
            || content.totalLength() <= 0L || content.length() <= 0L) {
            throw resourceNotFound();
        }
        return content;
    }

    private WorkspaceAccessContext commandContext(
        Long projectId,
        String token,
        FileAction action
    ) {
        WorkspaceAccessContext context = workspaceAccess.requireAccess(
            projectId, token, permission(action)
        );
        if (context.memberType() != ProjectMembership.MemberType.INTERNAL) {
            throw forbidden();
        }
        return context;
    }

    private UnifiedFileCommandDtos.CommandResult validate(
        WorkspaceAccessContext context,
        UnifiedFileCommandDtos.CommandResult result
    ) {
        if (result == null || result.projectId() == null || result.resource() == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(result.projectId()));
        Long resourceProjectId = parseProjectId(result.resource().projectId());
        if (!Objects.equals(parseProjectId(result.projectId()), resourceProjectId)) {
            workspaceAccess.requireResourceProject(context, resourceProjectId);
        }
        return result;
    }

    private UnifiedFileCommandDtos.UploadSession validateUpload(
        WorkspaceAccessContext context,
        UnifiedFileCommandDtos.UploadSession session
    ) {
        if (session == null || session.projectId() == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(session.projectId()));
        return session;
    }

    private UnifiedFileCommandDtos.FileTask validateTask(
        WorkspaceAccessContext context,
        UnifiedFileCommandDtos.FileTask task
    ) {
        if (task == null || task.projectId() == null || task.taskId() == null) {
            throw resourceNotFound();
        }
        workspaceAccess.requireResourceProject(context, parseProjectId(task.projectId()));
        return task;
    }

    private static FileAction batchAction(String value) {
        try {
            FileAction action = FileAction.valueOf(value == null ? "" : value.trim().toUpperCase());
            if (action == FileAction.MOVE || action == FileAction.COPY || action == FileAction.TRASH) {
                return action;
            }
        } catch (IllegalArgumentException ignored) {
            // Mapped below to the shared invalid-context error.
        }
        throw invalidContext();
    }

    private static ProjectPermission permission(FileAction action) {
        return new ProjectPermission("FILE", action.name(), DataScope.PROJECT);
    }

    private static String requireOpaque(String value) {
        if (value == null || value.isBlank() || value.length() > 256) {
            throw invalidContext();
        }
        return value;
    }

    private static String requireIdempotencyKey(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw invalidContext();
        }
        return value;
    }

    private static int normalizeLimit(int limit) {
        return limit <= 0 ? 50 : Math.min(limit, 100);
    }

    private static Long parseProjectId(String value) {
        try {
            return Long.valueOf(value);
        } catch (RuntimeException exception) {
            throw resourceNotFound();
        }
    }

    private static BusinessException invalidContext() {
        return new BusinessException(
            "FILE_ACCESS_CONTEXT_INVALID", "文件操作上下文无效，请刷新后重试", HttpStatus.BAD_REQUEST
        );
    }

    private static BusinessException forbidden() {
        return new BusinessException(
            "FILE_ACTION_FORBIDDEN", "当前成员不能执行该文件操作", HttpStatus.FORBIDDEN
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "FILE_RESOURCE_NOT_FOUND", "目标资源不存在或已无权访问", HttpStatus.NOT_FOUND
        );
    }
}
