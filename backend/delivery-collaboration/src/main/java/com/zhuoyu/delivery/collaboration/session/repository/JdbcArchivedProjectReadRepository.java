package com.zhuoyu.delivery.collaboration.session.repository;

import com.zhuoyu.delivery.core.project.repository.ProjectDisplayCodeSql;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcArchivedProjectReadRepository implements ArchivedProjectReadRepository {

    private static final String DISPLAY_CODE = ProjectDisplayCodeSql.expression("project");

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcArchivedProjectReadRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ArchivedMessageWorkspace> findArchivedMessageWorkspace(
        Long projectId,
        Long userId
    ) {
        var rows = jdbc.query("""
            SELECT DISTINCT
                   project.id AS project_id,
                   %s AS project_code,
                   project.name AS project_name,
                   member.id AS member_id,
                   member.auth_version AS member_auth_version,
                   collaboration_role.id AS collaboration_role_id,
                   collaboration_role.code AS collaboration_role_code,
                   collaboration_role.name AS collaboration_role_name,
                   collaboration_role.description AS collaboration_role_description,
                   collaboration_role.role_type AS collaboration_role_type,
                   CASE WHEN collaboration_role.code = 'PROJECT_OWNER' THEN 0 ELSE 1 END AS role_rank
            FROM core_user_project_roles assignment
            JOIN core_roles role
              ON role.id = assignment.role_id
             AND role.deleted = 0
             AND role.template_status = 'ACTIVE'
            JOIN core_role_permissions role_permission
              ON role_permission.role_id = role.id
             AND role_permission.deleted = 0
             AND role_permission.data_scope = 'PROJECT'
            JOIN core_permissions permission
              ON permission.id = role_permission.permission_id
             AND permission.deleted = 0
             AND permission.code = 'CHAT:VIEW:PROJECT'
            JOIN core_users employee
              ON employee.id = assignment.user_id
             AND employee.deleted = 0
             AND employee.status = 'ACTIVE'
             AND employee.account_type = 'COMPANY'
            JOIN core_projects project
             ON project.id = assignment.project_id
             AND project.deleted = 1
             AND project.status = 'INACTIVE'
             AND project.asset_status = 'ARCHIVED'
            JOIN collab_project_spaces space
              ON space.project_id = project.id
             AND space.status = 'ACTIVE'
            JOIN collab_project_members member
              ON member.project_id = project.id
             AND member.user_id = assignment.user_id
             AND member.member_type = 'INTERNAL'
             AND member.status = 'ACTIVE'
            JOIN collab_member_roles member_role
              ON member_role.project_id = member.project_id
             AND member_role.member_id = member.id
            JOIN collab_roles collaboration_role
              ON collaboration_role.project_id = member_role.project_id
             AND collaboration_role.id = member_role.role_id
             AND collaboration_role.status = 'ACTIVE'
            WHERE assignment.project_id = :projectId
              AND assignment.user_id = :userId
              AND assignment.deleted = 0
            ORDER BY role_rank, collaboration_role.id
            LIMIT 1
            """.formatted(DISPLAY_CODE), new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId), (resultSet, rowNumber) ->
                new ArchivedMessageWorkspace(
                    resultSet.getLong("project_id"),
                    resultSet.getString("project_code"),
                    resultSet.getString("project_name"),
                    resultSet.getLong("member_id"),
                    resultSet.getLong("member_auth_version"),
                    resultSet.getLong("collaboration_role_id"),
                    resultSet.getString("collaboration_role_code"),
                    resultSet.getString("collaboration_role_name"),
                    resultSet.getString("collaboration_role_description"),
                    resultSet.getString("collaboration_role_type")
                ));
        return rows.stream().findFirst();
    }
}
