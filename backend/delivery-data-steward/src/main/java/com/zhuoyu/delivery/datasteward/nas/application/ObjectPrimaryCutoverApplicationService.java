package com.zhuoyu.delivery.datasteward.nas.application;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.ObjectPrimaryCutoverRequest;
import com.zhuoyu.delivery.datasteward.nas.dto.ControlledNasDtos.ObjectPrimaryCutoverResponse;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.CutoverInventory;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.WorkspaceRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ObjectPrimaryCutoverApplicationService {

    private static final String MODULE_CODE = "data-steward";

    private final ProjectAccessApplicationService projectAccess;
    private final SystemRoleApplicationService systemRoles;
    private final LogicalDirectoryRepository repository;
    private final ObjectPrimaryCutoverPolicy policy;
    private final AuditLogApplicationService auditLog;

    public ObjectPrimaryCutoverApplicationService(
        ProjectAccessApplicationService projectAccess,
        SystemRoleApplicationService systemRoles,
        LogicalDirectoryRepository repository,
        ObjectPrimaryCutoverPolicy policy,
        AuditLogApplicationService auditLog
    ) {
        this.projectAccess = projectAccess;
        this.systemRoles = systemRoles;
        this.repository = repository;
        this.policy = policy;
        this.auditLog = auditLog;
    }

    @Transactional(readOnly = true)
    public ObjectPrimaryCutoverResponse preview(Long userId, Long projectId) {
        requireOperator(userId, projectId);
        WorkspaceRecord workspace = repository.findWorkspace(projectId)
            .orElseThrow(ObjectPrimaryCutoverApplicationService::workspaceMissing);
        return response(projectId, workspace, repository.readCutoverInventory(projectId));
    }

    @Transactional
    public ObjectPrimaryCutoverResponse execute(
        Long userId,
        Long projectId,
        ObjectPrimaryCutoverRequest request
    ) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException(
                "OBJECT_PRIMARY_CUTOVER_CONFIRMATION_REQUIRED",
                "切换对象主存逻辑目录需要明确确认",
                HttpStatus.BAD_REQUEST
            );
        }
        requireOperator(userId, projectId);
        repository.lockCutoverSourceRows(projectId);
        WorkspaceRecord workspace = repository.lockWorkspace(projectId)
            .orElseThrow(ObjectPrimaryCutoverApplicationService::workspaceMissing);
        long expectedGeneration = request.expectedGeneration() == null
            ? -1L : request.expectedGeneration();
        if (workspace.cutoverGeneration() == null || workspace.cutoverGeneration() != expectedGeneration) {
            throw new BusinessException(
                "OBJECT_PRIMARY_CUTOVER_STALE",
                "对象主存工作区状态已变化，请刷新后重新确认",
                HttpStatus.CONFLICT
            );
        }
        CutoverInventory inventory = repository.readCutoverInventory(projectId);
        ObjectPrimaryCutoverPolicy.Decision decision = decision(workspace, inventory);
        if (!decision.eligible()) {
            throw new BusinessException(
                "OBJECT_PRIMARY_CUTOVER_BLOCKED",
                "逻辑目录台账存在冲突，请先在数据质量中处理",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        if (!decision.alreadyCutOver()) {
            repository.promoteDirectoriesToLogicalObject(projectId, userId);
            repository.bindFilesToLogicalDirectories(projectId, userId);
            if (!repository.promoteWorkspace(
                projectId,
                workspace.cutoverGeneration(),
                decision.nextGeneration(),
                userId
            )) {
                throw new BusinessException(
                    "OBJECT_PRIMARY_CUTOVER_STALE",
                    "对象主存工作区状态已变化，请刷新后重新确认",
                    HttpStatus.CONFLICT
                );
            }
            auditLog.record(
                projectId,
                MODULE_CODE,
                "object-primary.cutover",
                "PROJECT_STORAGE_WORKSPACE",
                String.valueOf(projectId),
                userId,
                Map.of(
                    "cutoverGeneration", decision.nextGeneration(),
                    "objectStoredCount", inventory.objectStoredCount(),
                    "nasOnlyCount", inventory.nasOnlyCount(),
                    "legacyReadonlyEnabled", true
                )
            );
        }
        WorkspaceRecord updated = repository.findWorkspace(projectId)
            .orElseThrow(ObjectPrimaryCutoverApplicationService::workspaceMissing);
        return response(projectId, updated, inventory);
    }

    private void requireOperator(Long userId, Long projectId) {
        systemRoles.requireSuperAdmin(userId);
        projectAccess.requireAccessibleProject(userId, projectId);
    }

    private ObjectPrimaryCutoverResponse response(
        Long projectId,
        WorkspaceRecord workspace,
        CutoverInventory inventory
    ) {
        ObjectPrimaryCutoverPolicy.Decision decision = decision(workspace, inventory);
        return new ObjectPrimaryCutoverResponse(
            projectId,
            workspace.storageMode(),
            workspace.workspaceStatus(),
            workspace.cutoverGeneration(),
            workspace.legacyReadonlyEnabled(),
            decision.eligible(),
            decision.alreadyCutOver(),
            inventory.totalFileCount(),
            inventory.objectStoredCount(),
            inventory.nasOnlyCount(),
            inventory.repairRequiredCount(),
            inventory.directoryConflictCount(),
            inventory.unmappedFileCount(),
            decision.blockerCodes()
        );
    }

    private ObjectPrimaryCutoverPolicy.Decision decision(
        WorkspaceRecord workspace,
        CutoverInventory inventory
    ) {
        return policy.evaluate(new ObjectPrimaryCutoverPolicy.Input(
            true,
            workspace.storageMode(),
            workspace.workspaceStatus(),
            workspace.cutoverGeneration() == null ? 0L : workspace.cutoverGeneration(),
            inventory.objectStoredCount(),
            inventory.nasOnlyCount(),
            inventory.repairRequiredCount(),
            inventory.directoryConflictCount(),
            inventory.unmappedFileCount()
        ));
    }

    private static BusinessException workspaceMissing() {
        return new BusinessException(
            "OBJECT_PRIMARY_WORKSPACE_MISSING",
            "当前项目尚未建立对象存储工作区",
            HttpStatus.PRECONDITION_FAILED
        );
    }
}
