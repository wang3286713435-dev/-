package com.zhuoyu.delivery.core.projectrole.application;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.infrastructure.WebSessionSecrets;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectPermissionResponse;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateChangeItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplatePermissionItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateResponse;
import com.zhuoyu.delivery.core.projectrole.repository.ProjectRoleTemplateRepository;
import com.zhuoyu.delivery.core.user.application.AuthorizationChangeApplicationService;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProjectRoleTemplateApplicationService {

    private static final Pattern ROLE_CODE = Pattern.compile("[A-Z][A-Z0-9_]{2,63}");
    private static final Set<String> ROLE_STATUSES = Set.of("ACTIVE", "DISABLED");
    private static final Set<String> DATA_SCOPES = Set.of(
        "SELF", "UNIT", "DISCIPLINE", "SHARED", "PROJECT"
    );

    private final ProjectRoleTemplateRepository repository;
    private final SystemRoleApplicationService systemRoles;
    private final AuditLogApplicationService audit;

    public ProjectRoleTemplateApplicationService(
        ProjectRoleTemplateRepository repository,
        SystemRoleApplicationService systemRoles,
        AuditLogApplicationService audit
    ) {
        this.repository = repository;
        this.systemRoles = systemRoles;
        this.audit = audit;
    }

    public List<ProjectRoleTemplateResponse> listTemplates(Long operatorId) {
        systemRoles.requireManagement(operatorId);
        return repository.findTemplates();
    }

    public ProjectRoleTemplateResponse getTemplate(Long operatorId, String roleCode) {
        systemRoles.requireManagement(operatorId);
        String normalizedRoleCode = normalizeRoleCode(roleCode);
        return repository.findTemplate(normalizedRoleCode)
            .orElseThrow(() -> new BusinessException(
                "CORE_PROJECT_ROLE_TEMPLATE_NOT_FOUND",
                "项目角色模板不存在",
                HttpStatus.NOT_FOUND
            ));
    }

    public List<ProjectPermissionResponse> listPermissions(Long operatorId) {
        systemRoles.requireManagement(operatorId);
        return repository.findPermissions();
    }

    public PreparedProjectRoleTemplateChange prepareChange(
        Long operatorId,
        ProjectRoleTemplateChangeItem request
    ) {
        systemRoles.requireManagement(operatorId);
        ProjectRoleTemplateChangeItem change = normalizeChange(request);
        var current = repository.findTemplateVersion(change.code());
        current.ifPresent(template -> {
            if (template.protectedTemplate() || !"CUSTOM".equals(template.type())) {
                throw new BusinessException(
                    "CORE_ROLE_TEMPLATE_PROTECTED",
                    "默认角色和兼容角色不可直接修改，请复制为自定义角色",
                    HttpStatus.FORBIDDEN
                );
            }
        });
        List<String> permissionCodes = change.permissions().stream()
            .map(ProjectRoleTemplatePermissionItem::permissionCode)
            .toList();
        Map<String, Long> permissionIds = repository.findPermissionIds(permissionCodes);
        if (!permissionIds.keySet().containsAll(permissionCodes)
            || permissionIds.size() != permissionCodes.size()) {
            throw new BusinessException(
                "CORE_PERMISSION_INVALID",
                "角色包含不存在或已停用的权限",
                HttpStatus.BAD_REQUEST
            );
        }
        List<Long> affectedUserIds = current.isEmpty()
            ? List.of()
            : repository.findAssignedUserIds(change.code());
        long assignedProjects = current.isEmpty()
            ? 0L
            : repository.findAssignedProjectCount(change.code());
        long version = current.map(
            ProjectRoleTemplateRepository.TemplateVersionRecord::rowVersion
        ).orElse(0L);
        Long targetId = current.map(
            ProjectRoleTemplateRepository.TemplateVersionRecord::id
        ).orElseGet(() -> syntheticTargetId(change.code()));
        String requestDigest = WebSessionSecrets.sha256Base64Url(
            AuthorizationChangeApplicationService.PROJECT_ROLE_TEMPLATE
                + "|" + canonicalChange(change)
        );
        return new PreparedProjectRoleTemplateChange(
            targetId,
            version,
            change,
            permissionIds,
            affectedUserIds,
            requestDigest,
            new AuthorizationChangeSummary(
                AuthorizationChangeApplicationService.PROJECT_ROLE_TEMPLATE,
                null,
                change.name(),
                Math.toIntExact(assignedProjects),
                change.permissions().size(),
                List.of(change.code()),
                "ROLE_TEMPLATE",
                null,
                affectedUserIds.size(),
                null
            )
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProjectRoleTemplateResponse applyChange(
        Long operatorId,
        PreparedProjectRoleTemplateChange prepared,
        long expectedVersion
    ) {
        String roleCode = prepared.change().code();
        List<Long> affectedUsers = repository.findAssignedUserIds(roleCode);
        systemRoles.lockRoleTemplateWrite(operatorId, affectedUsers);
        var current = repository.lockTemplate(roleCode);
        if (!affectedUsers.equals(repository.findAssignedUserIds(roleCode))) {
            throw versionConflict();
        }
        if (current.isEmpty()) {
            if (expectedVersion != 0L) {
                throw versionConflict();
            }
            Long roleId = repository.insertCustomTemplate(prepared.change(), operatorId);
            if (roleId == null) {
                throw new IllegalStateException("custom role template id was not generated");
            }
            repository.replacePermissions(
                roleId,
                prepared.change().permissions(),
                prepared.permissionIds(),
                operatorId
            );
        } else {
            var template = current.get();
            if (template.protectedTemplate() || !"CUSTOM".equals(template.type())) {
                throw new BusinessException(
                    "CORE_ROLE_TEMPLATE_PROTECTED",
                    "默认角色和兼容角色不可直接修改，请复制为自定义角色",
                    HttpStatus.FORBIDDEN
                );
            }
            if (template.rowVersion() != expectedVersion
                || prepared.targetId() == null
                || !prepared.targetId().equals(template.id())) {
                throw versionConflict();
            }
            repository.updateCustomTemplate(
                template.id(),
                prepared.change(),
                expectedVersion,
                operatorId
            );
            repository.replacePermissions(
                template.id(),
                prepared.change().permissions(),
                prepared.permissionIds(),
                operatorId
            );
        }
        affectedUsers.forEach(userId -> systemRoles.invalidateAuthorizationSessions(
            userId,
            operatorId,
            "PROJECT_ROLE_TEMPLATE_CHANGED"
        ));
        audit.record(
            null,
            "core.project_role_template.update",
            "PROJECT_ROLE_TEMPLATE",
            roleCode,
            operatorId,
            Map.of(
                "status", prepared.change().status(),
                "permissionCodes", prepared.change().permissions().stream()
                    .map(ProjectRoleTemplatePermissionItem::permissionCode).toList(),
                "affectedUserIds", affectedUsers
            )
        );
        return repository.findTemplate(roleCode)
            .orElseThrow(() -> new IllegalStateException("saved role template is unavailable"));
    }

    private String normalizeRoleCode(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            throw new BusinessException(
                "CORE_PROJECT_ROLE_TEMPLATE_CODE_REQUIRED",
                "项目角色代码不能为空",
                HttpStatus.BAD_REQUEST
            );
        }
        return roleCode.trim().toUpperCase(Locale.ROOT);
    }

    private static ProjectRoleTemplateChangeItem normalizeChange(
        ProjectRoleTemplateChangeItem request
    ) {
        if (request == null) {
            throw new BusinessException(
                "CORE_ROLE_TEMPLATE_CHANGE_REQUIRED",
                "角色模板变更不能为空",
                HttpStatus.BAD_REQUEST
            );
        }
        String code = normalize(request.code());
        if (!ROLE_CODE.matcher(code).matches()) {
            throw new BusinessException(
                "CORE_ROLE_TEMPLATE_CODE_INVALID",
                "角色代码需以字母开头，仅使用大写字母、数字和下划线",
                HttpStatus.BAD_REQUEST
            );
        }
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty() || name.length() > 128) {
            throw new BusinessException(
                "CORE_ROLE_TEMPLATE_NAME_INVALID",
                "角色名称不能为空且不能超过 128 个字符",
                HttpStatus.BAD_REQUEST
            );
        }
        String description = request.description() == null
            ? null
            : request.description().trim();
        if (description != null && description.length() > 255) {
            throw new BusinessException(
                "CORE_ROLE_TEMPLATE_DESCRIPTION_INVALID",
                "角色说明不能超过 255 个字符",
                HttpStatus.BAD_REQUEST
            );
        }
        String status = normalize(request.status());
        if (!ROLE_STATUSES.contains(status)) {
            throw new BusinessException(
                "CORE_ROLE_TEMPLATE_STATUS_INVALID",
                "角色状态只能是启用或停用",
                HttpStatus.BAD_REQUEST
            );
        }
        Set<String> seen = new LinkedHashSet<>();
        List<ProjectRoleTemplatePermissionItem> permissions = request.permissions().stream()
            .map(permission -> new ProjectRoleTemplatePermissionItem(
                normalize(permission.permissionCode()),
                normalize(permission.dataScope())
            ))
            .peek(permission -> {
                if (!DATA_SCOPES.contains(permission.dataScope())) {
                    throw new BusinessException(
                        "CORE_ROLE_TEMPLATE_SCOPE_INVALID",
                        "角色权限包含不支持的数据范围",
                        HttpStatus.BAD_REQUEST
                    );
                }
                if (!seen.add(permission.permissionCode())) {
                    throw new BusinessException(
                        "CORE_ROLE_TEMPLATE_PERMISSION_DUPLICATED",
                        "同一角色不能重复配置相同权限",
                        HttpStatus.BAD_REQUEST
                    );
                }
            })
            .sorted(Comparator.comparing(ProjectRoleTemplatePermissionItem::permissionCode))
            .toList();
        return new ProjectRoleTemplateChangeItem(
            code,
            name,
            description == null || description.isEmpty() ? null : description,
            status,
            permissions
        );
    }

    private static String canonicalChange(ProjectRoleTemplateChangeItem change) {
        return change.code() + "|" + change.name() + "|"
            + (change.description() == null ? "" : change.description()) + "|"
            + change.status() + "|"
            + change.permissions().stream()
                .map(item -> item.permissionCode() + ":" + item.dataScope())
                .collect(java.util.stream.Collectors.joining(";"));
    }

    private static long syntheticTargetId(String roleCode) {
        return Integer.toUnsignedLong(roleCode.hashCode()) + 1L;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static BusinessException versionConflict() {
        return new BusinessException(
            "CORE_AUTHORIZATION_VERSION_CONFLICT",
            "角色模板已被其他管理员更新，请刷新后重新确认",
            HttpStatus.CONFLICT
        );
    }
}
