package com.zhuoyu.delivery.collaboration.project.application;

import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
public class CoreProjectRoleMapper {

    private static final String PROJECT_ADMIN = "PROJECT_ADMIN";
    private static final String DELIVERY_ENGINEER = "DELIVERY_ENGINEER";
    private static final String PROJECT_VIEWER = "PROJECT_VIEWER";

    public Mapping map(List<String> sourceRoleCodes) {
        Objects.requireNonNull(sourceRoleCodes, "sourceRoleCodes");
        if (sourceRoleCodes.isEmpty()) {
            throw new IllegalArgumentException("sourceRoleCodes must not be empty");
        }
        var roles = new LinkedHashSet<String>();
        var unknownRoles = new LinkedHashSet<String>();
        for (String sourceRoleCode : sourceRoleCodes) {
            String roleCode = Objects.requireNonNull(sourceRoleCode, "sourceRoleCode").trim();
            if (roleCode.isEmpty()) {
                throw new IllegalArgumentException("sourceRoleCode must not be blank");
            }
            roles.add(roleCode);
            if (!isKnown(roleCode)) {
                unknownRoles.add(roleCode);
            }
        }
        boolean projectAdmin = roles.contains(PROJECT_ADMIN) || roles.contains("PROJECT_OWNER");
        SystemRoleCode defaultRole = projectAdmin
            ? SystemRoleCode.PROJECT_OWNER
            : roles.contains("BIM_LEAD") ? SystemRoleCode.BIM_LEAD
                : roles.contains(DELIVERY_ENGINEER) || roles.contains("DELIVERY_MEMBER") || roles.contains("PARTICIPANT")
                    ? SystemRoleCode.PARTICIPANT : SystemRoleCode.OBSERVER;
        return new Mapping(defaultRole, projectAdmin, List.copyOf(unknownRoles));
    }

    private static boolean isKnown(String roleCode) {
        return PROJECT_ADMIN.equals(roleCode)
            || DELIVERY_ENGINEER.equals(roleCode)
            || "PARTICIPANT".equals(roleCode)
            || "PROJECT_OWNER".equals(roleCode)
            || "BIM_LEAD".equals(roleCode)
            || "DELIVERY_MEMBER".equals(roleCode)
            || "OBSERVER".equals(roleCode)
            || PROJECT_VIEWER.equals(roleCode);
    }

    public record Mapping(
        SystemRoleCode defaultRole,
        boolean projectAdmin,
        List<String> unknownRoleCodes
    ) {
    }
}
