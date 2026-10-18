package com.zhuoyu.delivery.collaboration.membership.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class DefaultProjectRoleCatalog {

    private static final List<String> BUSINESS_MODULES = List.of(
        "PLAN", "DESIGN", "DOCUMENT", "MEETING", "SITE", "BIM", "FILE", "DELIVERY"
    );

    private static final List<String> FILE_MANAGER_ACTIONS = List.of(
        "CREATE_DIR", "UPLOAD", "UPLOAD_VERSION", "COPY",
        "MOVE", "RENAME", "SWITCH_CURRENT", "TRASH", "RESTORE", "ZIP"
    );

    private static final List<RoleTemplate> TEMPLATES = List.of(
        new RoleTemplate(
            SystemRoleCode.PROJECT_OWNER,
            "管理当前项目团队、流程与全局业务",
            ownerPermissions()
        ),
        new RoleTemplate(
            SystemRoleCode.DISCIPLINE_LEAD,
            "管理本专业计划、设计、问题和交付",
            withM1FileActions(permissions(
                DataScope.DISCIPLINE,
                List.of("HOME", "PLAN", "DESIGN", "SITE", "BIM", "FILE", "DELIVERY"),
                "VIEW", "CREATE", "EDIT", "SUBMIT", "APPROVE", "ASSIGN", "CLOSE", "COMMENT"
            ))
        ),
        new RoleTemplate(
            SystemRoleCode.PARTICIPANT,
            "创建和处理本人职责内事项",
            participantPermissions()
        ),
        new RoleTemplate(
            SystemRoleCode.REVIEWER,
            "处理被分配的审批、退回和复审",
            withM1FileActions(permissions(
                DataScope.SHARED,
                List.of("HOME", "PLAN", "DESIGN", "DOCUMENT", "MEETING", "SITE", "BIM", "FILE", "DELIVERY"),
                "VIEW", "APPROVE", "RETURN", "COMMENT"
            ))
        ),
        new RoleTemplate(
            SystemRoleCode.DOCUMENT_CONTROLLER,
            "管理公文、会议、编号、收发和归档",
            withM1FileActions(permissions(
                DataScope.PROJECT,
                List.of("HOME", "DOCUMENT", "MEETING", "FILE", "DELIVERY"),
                "VIEW", "CREATE", "EDIT", "SUBMIT", "APPROVE", "ASSIGN", "CLOSE", "DOWNLOAD", "COMMENT"
            ))
        ),
        new RoleTemplate(
            SystemRoleCode.BIM_LEAD,
            "管理模型协同、BIM 问题、视点和构件关联",
            withM1FileActions(permissions(
                DataScope.PROJECT,
                List.of("HOME", "BIM", "SITE", "FILE"),
                "VIEW", "CREATE", "EDIT", "SUBMIT", "APPROVE", "ASSIGN", "CLOSE", "COMMENT"
            ))
        ),
        new RoleTemplate(
            SystemRoleCode.EXTERNAL_PARTICIPANT,
            "仅处理邀请或明确共享范围内事项",
            permissions(
                DataScope.SHARED,
                List.of("HOME", "DESIGN", "DOCUMENT", "SITE", "DELIVERY"),
                "VIEW", "CREATE", "EDIT", "SUBMIT", "COMMENT"
            )
        ),
        new RoleTemplate(
            SystemRoleCode.OBSERVER,
            "只读查看被授权的项目摘要和记录",
            permissions(
                DataScope.SHARED,
                List.of("HOME", "PLAN", "DESIGN", "DOCUMENT", "MEETING", "SITE", "BIM", "FILE", "DELIVERY", "REPORT"),
                "VIEW"
            )
        )
    );

    private DefaultProjectRoleCatalog() {
    }

    public static List<RoleTemplate> templates() {
        return TEMPLATES;
    }

    public static RoleTemplate template(SystemRoleCode code) {
        return TEMPLATES.stream()
            .filter(template -> template.code() == code)
            .findFirst()
            .orElseThrow();
    }

    private static List<ProjectPermission> ownerPermissions() {
        List<ProjectPermission> result = new ArrayList<>();
        result.add(new ProjectPermission("HOME", "VIEW", DataScope.PROJECT));
        for (String module : BUSINESS_MODULES) {
            addPermissions(
                result,
                DataScope.PROJECT,
                module,
                "VIEW", "CREATE", "EDIT", "SUBMIT", "APPROVE", "RETURN", "ASSIGN", "CLOSE", "DOWNLOAD", "COMMENT"
            );
        }
        addPermissions(result, DataScope.PROJECT, "REPORT", "VIEW", "EXPORT");
        addPermissions(result, DataScope.PROJECT, "TEAM", "VIEW", "MANAGE");
        addPermissions(result, DataScope.PROJECT, "FILE", "PREVIEW");
        addPermissions(result, DataScope.PROJECT, "BIM", "UPLOAD_VERSION", "MOVE_NODE", "ARCHIVE", "RESTORE");
        addPermissions(result, DataScope.PROJECT, "BUSINESS", "VIEW", "EDIT");
        addM1FileActions(result);
        return List.copyOf(result);
    }

    private static List<ProjectPermission> participantPermissions() {
        List<ProjectPermission> result = new ArrayList<>(permissions(
            DataScope.SELF,
            List.of("HOME", "PLAN", "DESIGN", "DOCUMENT", "MEETING", "SITE", "DELIVERY"),
            "VIEW", "CREATE", "EDIT", "SUBMIT", "COMMENT"
        ));
        addPermissions(result, DataScope.PROJECT, "FILE", "VIEW", "PREVIEW", "DOWNLOAD");
        addPermissions(
            result,
            DataScope.PROJECT,
            "BIM",
            "VIEW", "DOWNLOAD", "CREATE", "UPLOAD_VERSION"
        );
        addM1FileActions(result);
        return List.copyOf(result);
    }

    private static List<ProjectPermission> withM1FileActions(List<ProjectPermission> permissions) {
        List<ProjectPermission> result = new ArrayList<>(permissions);
        addM1FileActions(result);
        return List.copyOf(result);
    }

    private static void addM1FileActions(List<ProjectPermission> target) {
        FILE_MANAGER_ACTIONS.stream()
            .map(action -> new ProjectPermission("FILE", action, DataScope.PROJECT))
            .forEach(target::add);
    }

    private static List<ProjectPermission> permissions(
        DataScope dataScope,
        List<String> modules,
        String... actions
    ) {
        List<ProjectPermission> result = new ArrayList<>();
        for (String module : modules) {
            addPermissions(result, dataScope, module, actions);
        }
        return List.copyOf(result);
    }

    private static void addPermissions(
        List<ProjectPermission> target,
        DataScope dataScope,
        String module,
        String... actions
    ) {
        Arrays.stream(actions)
            .map(action -> new ProjectPermission(module, action, dataScope))
            .forEach(target::add);
    }
}
