package com.zhuoyu.delivery.collaboration.portal;

import java.util.List;

public final class PortalDtos {

    private PortalDtos() {
    }

    public record ProjectSummary(
        Long projectId,
        String projectCode,
        String projectName,
        List<String> roleNames,
        String projectType
    ) {
        public ProjectSummary(Long projectId, String projectCode, String projectName, List<String> roleNames) {
            this(projectId, projectCode, projectName, roleNames, "PROJECT");
        }
    }

    public record ProjectMember(
        Long memberId,
        Long userId,
        String displayName,
        String phoneMasked,
        String memberType,
        Long unitId,
        String unitName,
        List<Long> roleIds,
        List<String> roleNames,
        String status,
        Long authVersion
    ) {
    }

    public record CollaborationProjectMemberDirectoryEntry(
        Long memberId,
        Long userId,
        String displayName,
        String phoneMasked,
        String memberType,
        Long unitId,
        String unitName,
        List<Long> roleIds,
        List<String> roleNames,
        String status,
        Long authVersion,
        DirectConversationState directConversationState,
        String directConversationTargetId,
        boolean isCurrentUser
    ) {
        public CollaborationProjectMemberDirectoryEntry {
            java.util.Objects.requireNonNull(
                directConversationState,
                "directConversationState"
            );
        }

        public static CollaborationProjectMemberDirectoryEntry from(
            ProjectMember member,
            DirectConversationState directConversationState,
            String directConversationTargetId,
            boolean isCurrentUser
        ) {
            return new CollaborationProjectMemberDirectoryEntry(
                member.memberId(),
                member.userId(),
                member.displayName(),
                member.phoneMasked(),
                member.memberType(),
                member.unitId(),
                member.unitName(),
                member.roleIds(),
                member.roleNames(),
                member.status(),
                member.authVersion(),
                directConversationState,
                directConversationTargetId,
                isCurrentUser
            );
        }
    }

    public enum DirectConversationState {
        AVAILABLE,
        SELF,
        REQUESTER_CHAT_FORBIDDEN,
        TARGET_CHAT_UNAVAILABLE,
        EXTERNAL,
        MEMBER_DISABLED
    }

    public record RolePermission(
        String module,
        String action,
        String dataScope
    ) {
    }

    public record ProjectRole(
        Long roleId,
        String roleCode,
        String roleName,
        String description,
        String roleType,
        String status,
        boolean builtIn,
        List<RolePermission> permissions
    ) {
    }

    public record ProjectUnit(
        Long unitId,
        String unitName,
        String unitType,
        String status
    ) {
    }
}
