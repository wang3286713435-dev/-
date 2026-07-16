package com.zhuoyu.delivery.collaboration.portal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcCollaborationPortalRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcCollaborationPortalRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<PortalDtos.ProjectSummary> findActiveProjectsForUser(Long userId) {
        Map<Long, ProjectAccumulator> projects = new LinkedHashMap<>();
        jdbcTemplate.query("""
            SELECT p.id AS project_id,
                   p.code AS project_code,
                   p.name AS project_name,
                   r.id AS role_id,
                   r.name AS role_name
            FROM collab_project_members m
            JOIN collab_project_spaces s ON s.project_id = m.project_id
                AND s.status = 'ACTIVE'
            JOIN core_projects p ON p.id = m.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
            LEFT JOIN collab_member_roles mr ON mr.project_id = m.project_id
                AND mr.member_id = m.id
            LEFT JOIN collab_roles r ON r.project_id = mr.project_id
                AND r.id = mr.role_id
                AND r.status = 'ACTIVE'
            WHERE m.user_id = :userId
              AND m.status = 'ACTIVE'
              AND EXISTS (
                  SELECT 1
                  FROM core_user_project_roles upr
                  JOIN core_roles core_role ON core_role.id = upr.role_id
                      AND core_role.deleted = 0
                  WHERE upr.user_id = m.user_id
                    AND upr.project_id = m.project_id
                    AND upr.deleted = 0
              )
            ORDER BY p.id, r.id
            """, new MapSqlParameterSource("userId", userId), resultSet -> {
                Long projectId = resultSet.getLong("project_id");
                String projectCode = resultSet.getString("project_code");
                String projectName = resultSet.getString("project_name");
                ProjectAccumulator project = projects.computeIfAbsent(projectId, ignored -> new ProjectAccumulator(
                    projectId,
                    projectCode,
                    projectName
                ));
                Long roleId = (Long) resultSet.getObject("role_id");
                if (roleId != null) {
                    project.addRole(roleId, resultSet.getString("role_name"));
                }
            });
        return projects.values().stream().map(ProjectAccumulator::toResponse).toList();
    }

    public List<PortalDtos.ProjectMember> findProjectMembers(Long projectId) {
        Map<Long, MemberAccumulator> members = new LinkedHashMap<>();
        jdbcTemplate.query("""
            SELECT m.id AS member_id,
                   m.user_id,
                   u.display_name,
                   u.phone_number,
                   m.member_type,
                   m.unit_id,
                   unit.name AS unit_name,
                   m.status AS member_status,
                   r.id AS role_id,
                   r.name AS role_name
            FROM collab_project_members m
            JOIN core_users u ON u.id = m.user_id
            LEFT JOIN collab_units unit ON unit.project_id = m.project_id
                AND unit.id = m.unit_id
            LEFT JOIN collab_member_roles mr ON mr.project_id = m.project_id
                AND mr.member_id = m.id
            LEFT JOIN collab_roles r ON r.project_id = mr.project_id
                AND r.id = mr.role_id
                AND r.status = 'ACTIVE'
            WHERE m.project_id = :projectId
            ORDER BY m.id, r.id
            """, new MapSqlParameterSource("projectId", projectId), resultSet -> {
                Long memberId = resultSet.getLong("member_id");
                Long userId = resultSet.getLong("user_id");
                String displayName = resultSet.getString("display_name");
                String phoneMasked = maskPhone(resultSet.getString("phone_number"));
                String memberType = resultSet.getString("member_type");
                Long unitId = (Long) resultSet.getObject("unit_id");
                String unitName = resultSet.getString("unit_name");
                String status = resultSet.getString("member_status");
                MemberAccumulator member = members.computeIfAbsent(memberId, ignored -> new MemberAccumulator(
                    memberId,
                    userId,
                    displayName,
                    phoneMasked,
                    memberType,
                    unitId,
                    unitName,
                    status
                ));
                Long roleId = (Long) resultSet.getObject("role_id");
                if (roleId != null) {
                    member.addRole(roleId, resultSet.getString("role_name"));
                }
            });
        return members.values().stream().map(MemberAccumulator::toResponse).toList();
    }

    public List<PortalDtos.ProjectRole> findProjectRoles(Long projectId) {
        Map<Long, RoleAccumulator> roles = new LinkedHashMap<>();
        jdbcTemplate.query("""
            SELECT r.id AS role_id,
                   r.code AS role_code,
                   r.name AS role_name,
                   r.role_type,
                   rp.id AS permission_id,
                   rp.module_code,
                   rp.action_code,
                   rp.data_scope
            FROM collab_roles r
            LEFT JOIN collab_role_permissions rp ON rp.project_id = r.project_id
                AND rp.role_id = r.id
            WHERE r.project_id = :projectId
              AND r.status = 'ACTIVE'
            ORDER BY r.id, rp.id
            """, new MapSqlParameterSource("projectId", projectId), resultSet -> {
                Long roleId = resultSet.getLong("role_id");
                String roleCode = resultSet.getString("role_code");
                String roleName = resultSet.getString("role_name");
                boolean builtIn = "SYSTEM".equals(resultSet.getString("role_type"));
                RoleAccumulator role = roles.computeIfAbsent(roleId, ignored -> new RoleAccumulator(
                    roleId,
                    roleCode,
                    roleName,
                    builtIn
                ));
                Long permissionId = (Long) resultSet.getObject("permission_id");
                if (permissionId != null) {
                    role.addPermission(permissionId, new PortalDtos.RolePermission(
                        resultSet.getString("module_code"),
                        resultSet.getString("action_code"),
                        resultSet.getString("data_scope")
                    ));
                }
            });
        return roles.values().stream().map(RoleAccumulator::toResponse).toList();
    }

    public List<PortalDtos.ProjectUnit> findProjectUnits(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, name, unit_type, status
            FROM collab_units
            WHERE project_id = :projectId
            ORDER BY id
            """, new MapSqlParameterSource("projectId", projectId), (resultSet, rowNum) ->
            new PortalDtos.ProjectUnit(
                resultSet.getLong("id"),
                resultSet.getString("name"),
                resultSet.getString("unit_type"),
                resultSet.getString("status")
            )
        );
    }

    private static String maskPhone(String phoneNumber) {
        if (phoneNumber == null || phoneNumber.isBlank()) {
            return null;
        }
        String digits = phoneNumber.replaceAll("\\D", "");
        if (digits.length() == 13 && digits.startsWith("86")) {
            digits = digits.substring(2);
        }
        if (digits.length() < 7) {
            return "****";
        }
        return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
    }

    private static final class ProjectAccumulator {
        private final Long projectId;
        private final String projectCode;
        private final String projectName;
        private final Map<Long, String> roles = new LinkedHashMap<>();

        private ProjectAccumulator(Long projectId, String projectCode, String projectName) {
            this.projectId = projectId;
            this.projectCode = projectCode;
            this.projectName = projectName;
        }

        private void addRole(Long roleId, String roleName) {
            roles.putIfAbsent(roleId, roleName);
        }

        private PortalDtos.ProjectSummary toResponse() {
            return new PortalDtos.ProjectSummary(
                projectId,
                projectCode,
                projectName,
                new ArrayList<>(roles.values())
            );
        }
    }

    private static final class MemberAccumulator {
        private final Long memberId;
        private final Long userId;
        private final String displayName;
        private final String phoneMasked;
        private final String memberType;
        private final Long unitId;
        private final String unitName;
        private final String status;
        private final Map<Long, String> roles = new LinkedHashMap<>();

        private MemberAccumulator(
            Long memberId,
            Long userId,
            String displayName,
            String phoneMasked,
            String memberType,
            Long unitId,
            String unitName,
            String status
        ) {
            this.memberId = memberId;
            this.userId = userId;
            this.displayName = displayName;
            this.phoneMasked = phoneMasked;
            this.memberType = memberType;
            this.unitId = unitId;
            this.unitName = unitName;
            this.status = status;
        }

        private void addRole(Long roleId, String roleName) {
            roles.putIfAbsent(roleId, roleName);
        }

        private PortalDtos.ProjectMember toResponse() {
            return new PortalDtos.ProjectMember(
                memberId,
                userId,
                displayName,
                phoneMasked,
                memberType,
                unitId,
                unitName,
                new ArrayList<>(roles.keySet()),
                new ArrayList<>(roles.values()),
                status
            );
        }
    }

    private static final class RoleAccumulator {
        private final Long roleId;
        private final String roleCode;
        private final String roleName;
        private final boolean builtIn;
        private final Map<Long, PortalDtos.RolePermission> permissions = new LinkedHashMap<>();

        private RoleAccumulator(Long roleId, String roleCode, String roleName, boolean builtIn) {
            this.roleId = roleId;
            this.roleCode = roleCode;
            this.roleName = roleName;
            this.builtIn = builtIn;
        }

        private void addPermission(Long permissionId, PortalDtos.RolePermission permission) {
            permissions.putIfAbsent(permissionId, permission);
        }

        private PortalDtos.ProjectRole toResponse() {
            return new PortalDtos.ProjectRole(
                roleId,
                roleCode,
                roleName,
                builtIn,
                new ArrayList<>(permissions.values())
            );
        }
    }
}
