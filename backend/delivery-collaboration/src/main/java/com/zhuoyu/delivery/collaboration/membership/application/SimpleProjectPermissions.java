package com.zhuoyu.delivery.collaboration.membership.application;

import com.zhuoyu.delivery.collaboration.membership.domain.*;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Projects and file abilities are derived from the same live core membership decision as DataHub. */
@Component
public class SimpleProjectPermissions {
    private final AuthorizationGateway authorization;
    public SimpleProjectPermissions(AuthorizationGateway authorization) { this.authorization = authorization; }
    public boolean enabled() { return authorization.usesSimpleProjectMembership(); }

    public List<ProjectPermission> resolve(Long projectId, Long userId) {
        Set<String> codes = authorization.listEffectivePermissions(userId, projectId).stream()
            .map(grant -> grant.code()).collect(Collectors.toSet());
        if (!codes.contains("CORE_PROJECT_SWITCH")) { return List.of(); }
        var known = DefaultProjectRoleCatalog.template(SystemRoleCode.PROJECT_OWNER).permissions();
        if (codes.contains("CORE_PROJECT_ROLE_MANAGE")) { return known; }
        return known.stream().filter(permission -> {
            String module = permission.moduleCode();
            String action = permission.actionCode();
            if ("FILE".equals(module)) {
                String code = switch (action) {
                    case "VIEW" -> "FILE:VIEW:PROJECT";
                    case "PREVIEW" -> "DATA_STEWARD_FILE_PREVIEW";
                    case "DOWNLOAD" -> "FILE:DOWNLOAD:PROJECT";
                    default -> "FILE:" + action;
                };
                return codes.contains(code)
                    && (!"PREVIEW".equals(action) || codes.contains("FILE:VIEW:PROJECT"))
                    && (!"DOWNLOAD".equals(action) || codes.contains("DATA_STEWARD_FILE_DOWNLOAD"));
            }
            if ("BIM".equals(module)) {
                return "VIEW".equals(action) && codes.contains("BIM:VIEW_LIGHTWEIGHT:PROJECT")
                    || "DOWNLOAD".equals(action) && codes.contains("BIM:DOWNLOAD_IFC:PROJECT");
            }
            // Project summaries/progress remain readable; workflow administration remains administrator-only.
            return "VIEW".equals(action) && Set.of("HOME", "PLAN", "DESIGN", "DOCUMENT", "MEETING",
                "SITE", "DELIVERY", "BUSINESS", "TEAM").contains(module);
        }).toList();
    }
}
