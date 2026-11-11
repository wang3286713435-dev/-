package com.zhuoyu.delivery.collaboration.portal;

import com.zhuoyu.delivery.core.project.repository.ProjectDisplayCodeSql;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcCollaborationPortalRepository {

    private static final String DISPLAY_CODE = ProjectDisplayCodeSql.expression("p");

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcCollaborationPortalRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<PortalDtos.ProjectSummary> findInternalProjectsForUser(Long userId) {
        Map<Long, ProjectAccumulator> projects = new LinkedHashMap<>();
        jdbcTemplate.query("""
            SELECT p.id AS project_id,
                   %s AS project_code,
                   p.name AS project_name,
                   r.id AS role_id,
                   r.name AS role_name
            FROM core_user_project_roles upr
            JOIN core_roles core_role ON core_role.id = upr.role_id
                AND core_role.deleted = 0
            JOIN core_projects p ON p.id = upr.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
            LEFT JOIN collab_project_spaces s ON s.project_id = p.id
                AND s.status = 'ACTIVE'
            LEFT JOIN collab_project_members m ON m.project_id = p.id
                AND m.user_id = upr.user_id
                AND m.member_type = 'INTERNAL'
                AND m.status = 'ACTIVE'
                AND s.id IS NOT NULL
            LEFT JOIN collab_member_roles mr ON mr.project_id = m.project_id
                AND mr.member_id = m.id
            LEFT JOIN collab_roles r ON r.project_id = mr.project_id
                AND r.id = mr.role_id
                AND r.status = 'ACTIVE'
            WHERE upr.user_id = :userId
              AND upr.deleted = 0
            ORDER BY p.id, r.id
            """.formatted(DISPLAY_CODE), new MapSqlParameterSource("userId", userId), resultSet -> {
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

    public List<Long> findActiveInternalMembershipProjectIdsForUser(Long userId) {
        return jdbcTemplate.queryForList("""
            SELECT DISTINCT m.project_id
            FROM collab_project_members m
            JOIN collab_project_spaces s ON s.project_id = m.project_id
                AND s.status = 'ACTIVE'
            WHERE m.user_id = :userId
              AND m.member_type = 'INTERNAL'
              AND m.status = 'ACTIVE'
            ORDER BY m.project_id
            """, new MapSqlParameterSource("userId", userId), Long.class);
    }

    public java.util.Set<Long> findTemporaryProjectIds(java.util.Collection<Long> projectIds) {
        if (projectIds.isEmpty()) return java.util.Set.of();
        return java.util.Set.copyOf(jdbcTemplate.queryForList("""
            SELECT id FROM core_projects WHERE id IN (:projectIds)
                AND asset_source='TEMPORARY' AND deleted=0 AND status='ACTIVE'
            """, new MapSqlParameterSource("projectIds", projectIds), Long.class));
    }

    public List<PortalDtos.ProjectSummary> findExternalProjectsForUser(Long userId) {
        Map<Long, ProjectAccumulator> projects = new LinkedHashMap<>();
        jdbcTemplate.query("""
            SELECT p.id AS project_id,
                   %s AS project_code,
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
              AND m.member_type = 'EXTERNAL'
              AND m.status = 'ACTIVE'
            ORDER BY p.id, r.id
            """.formatted(DISPLAY_CODE), new MapSqlParameterSource("userId", userId), resultSet -> {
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
        return findProjectDirectoryRows(projectId).stream()
            .map(ProjectDirectoryRow::member)
            .toList();
    }

    public List<ProjectDirectoryRow> findProjectDirectoryRows(Long projectId) {
        Map<Long, MemberAccumulator> members = new LinkedHashMap<>();
        jdbcTemplate.query("""
            SELECT m.id AS member_id,
                   m.public_id AS member_public_id,
                   m.user_id,
                   u.display_name,
                   u.phone_number,
                   u.status AS user_status,
                   m.member_type,
                   m.unit_id,
                   unit.name AS unit_name,
                   m.status AS member_status,
                   m.auth_version,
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
                String memberPublicId = resultSet.getString("member_public_id");
                Long userId = resultSet.getLong("user_id");
                String displayName = resultSet.getString("display_name");
                String phoneMasked = maskPhone(resultSet.getString("phone_number"));
                String userStatus = resultSet.getString("user_status");
                String memberType = resultSet.getString("member_type");
                Long unitId = (Long) resultSet.getObject("unit_id");
                String unitName = resultSet.getString("unit_name");
                String status = resultSet.getString("member_status");
                Long authVersion = resultSet.getLong("auth_version");
                MemberAccumulator member = members.computeIfAbsent(memberId, ignored -> new MemberAccumulator(
                    memberId,
                    memberPublicId,
                    userId,
                    displayName,
                    phoneMasked,
                    userStatus,
                    memberType,
                    unitId,
                    unitName,
                    status,
                    authVersion
                ));
                Long roleId = (Long) resultSet.getObject("role_id");
                if (roleId != null) {
                    member.addRole(roleId, resultSet.getString("role_name"));
                }
            });
        return members.values().stream().map(MemberAccumulator::toDirectoryRow).toList();
    }

    public List<PortalDtos.ProjectRole> findProjectRoles(Long projectId) {
        Map<Long, RoleAccumulator> roles = new LinkedHashMap<>();
        jdbcTemplate.query("""
            SELECT r.id AS role_id,
                   r.code AS role_code,
                   r.name AS role_name,
                   r.description,
                   r.role_type,
                   r.status AS role_status,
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
                String description = resultSet.getString("description");
                String roleType = resultSet.getString("role_type");
                String status = resultSet.getString("role_status");
                boolean builtIn = "SYSTEM".equals(roleType);
                RoleAccumulator role = roles.computeIfAbsent(roleId, ignored -> new RoleAccumulator(
                    roleId,
                    roleCode,
                    roleName,
                    description,
                    roleType,
                    status,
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
        private final String memberPublicId;
        private final Long userId;
        private final String displayName;
        private final String phoneMasked;
        private final String userStatus;
        private final String memberType;
        private final Long unitId;
        private final String unitName;
        private final String status;
        private final Long authVersion;
        private final Map<Long, String> roles = new LinkedHashMap<>();

        private MemberAccumulator(
            Long memberId,
            String memberPublicId,
            Long userId,
            String displayName,
            String phoneMasked,
            String userStatus,
            String memberType,
            Long unitId,
            String unitName,
            String status,
            Long authVersion
        ) {
            this.memberId = memberId;
            this.memberPublicId = memberPublicId;
            this.userId = userId;
            this.displayName = displayName;
            this.phoneMasked = phoneMasked;
            this.userStatus = userStatus;
            this.memberType = memberType;
            this.unitId = unitId;
            this.unitName = unitName;
            this.status = status;
            this.authVersion = authVersion;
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
                status,
                authVersion
            );
        }

        private ProjectDirectoryRow toDirectoryRow() {
            return new ProjectDirectoryRow(toResponse(), memberPublicId, userStatus);
        }
    }

    public record ProjectDirectoryRow(
        PortalDtos.ProjectMember member,
        String memberPublicId,
        String userStatus
    ) {
    }

    private static final class RoleAccumulator {
        private final Long roleId;
        private final String roleCode;
        private final String roleName;
        private final String description;
        private final String roleType;
        private final String status;
        private final boolean builtIn;
        private final Map<Long, PortalDtos.RolePermission> permissions = new LinkedHashMap<>();

        private RoleAccumulator(
            Long roleId,
            String roleCode,
            String roleName,
            String description,
            String roleType,
            String status,
            boolean builtIn
        ) {
            this.roleId = roleId;
            this.roleCode = roleCode;
            this.roleName = roleName;
            this.description = description;
            this.roleType = roleType;
            this.status = status;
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
                description,
                roleType,
                status,
                builtIn,
                new ArrayList<>(permissions.values())
            );
        }
    }
}
