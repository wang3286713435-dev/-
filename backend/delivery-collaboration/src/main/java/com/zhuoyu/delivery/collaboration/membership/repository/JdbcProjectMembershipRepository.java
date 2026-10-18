package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcProjectMembershipRepository implements ProjectMembershipRepository {

    private static final RowMapper<ProjectMembership> ROW_MAPPER = JdbcProjectMembershipRepository::map;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcProjectMembershipRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ProjectMembership upsertActiveInternal(Long projectId, Long userId, Long invitedBy) {
        jdbcTemplate.update("""
            INSERT IGNORE INTO collab_project_members (
                public_id, project_id, user_id, member_type, status, auth_version, invited_by
            ) VALUES (
                CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))),
                :projectId, :userId, 'INTERNAL', 'ACTIVE', 1, :invitedBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("invitedBy", invitedBy));
        return findByProjectAndUser(projectId, userId).stream()
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("当前项目成员初始化失败"));
    }

    @Override
    public Optional<ProjectMembership> findActiveByProjectAndUser(Long projectId, Long userId) {
        return findByProjectAndUser(projectId, userId).stream()
            .filter(ProjectMembership::isActive)
            .findFirst();
    }

    @Override
    public Optional<ProjectMembership> findByProjectAndId(Long projectId, Long memberId) {
        List<ProjectMembership> rows = jdbcTemplate.query("""
            SELECT id, project_id, user_id, unit_id, member_type, status,
                   auth_version, invited_by, joined_at
            FROM collab_project_members
            WHERE project_id = :projectId
              AND id = :memberId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ProjectMembership> findByProjectAndIdForUpdate(Long projectId, Long memberId) {
        List<ProjectMembership> rows = jdbcTemplate.query("""
            SELECT id, project_id, user_id, unit_id, member_type, status,
                   auth_version, invited_by, joined_at
            FROM collab_project_members
            WHERE project_id = :projectId
              AND id = :memberId
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ProjectMembership> findInternalByProjectForUpdate(Long projectId) {
        return jdbcTemplate.query("""
            SELECT id, project_id, user_id, unit_id, member_type, status,
                   auth_version, invited_by, joined_at
            FROM collab_project_members
            WHERE project_id = :projectId
              AND member_type = 'INTERNAL'
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource("projectId", projectId), ROW_MAPPER);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ProjectMembership> findInternalByProjectAndUserForUpdate(Long projectId, Long userId) {
        List<ProjectMembership> rows = jdbcTemplate.query("""
            SELECT id, project_id, user_id, unit_id, member_type, status,
                   auth_version, invited_by, joined_at
            FROM collab_project_members
            WHERE project_id = :projectId
              AND user_id = :userId
              AND member_type = 'INTERNAL'
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isLastActiveProjectOwnerForUpdate(Long projectId, Long memberId) {
        List<Long> activeOwnerIds = jdbcTemplate.query("""
            SELECT m.id
            FROM collab_project_members m
            JOIN collab_member_roles mr
              ON mr.project_id = m.project_id
             AND mr.member_id = m.id
            JOIN collab_roles r
              ON r.project_id = mr.project_id
             AND r.id = mr.role_id
            WHERE m.project_id = :projectId
              AND m.status = 'ACTIVE'
              AND r.status = 'ACTIVE'
              AND r.code = 'PROJECT_OWNER'
            ORDER BY m.id
            FOR UPDATE
            """, new MapSqlParameterSource("projectId", projectId),
            (resultSet, rowNum) -> resultSet.getLong("id"));
        return activeOwnerIds.size() == 1 && activeOwnerIds.getFirst().equals(memberId);
    }

    @Override
    public boolean disable(Long projectId, Long memberId) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_project_members
            SET status = 'DISABLED',
                auth_version = auth_version + 1,
                disabled_at = CURRENT_TIMESTAMP
            WHERE project_id = :projectId
              AND id = :memberId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId));
        return updated == 1;
    }

    @Override
    public boolean reactivateInternal(Long projectId, Long memberId, Long invitedBy) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_project_members
            SET status = 'ACTIVE',
                messaging_episode_auth_version = auth_version + 1,
                auth_version = auth_version + 1,
                messaging_episode = messaging_episode + 1,
                messaging_episode_started_at = CURRENT_TIMESTAMP(6),
                invited_by = :invitedBy,
                disabled_at = NULL
            WHERE project_id = :projectId
              AND id = :memberId
              AND member_type = 'INTERNAL'
              AND status = 'DISABLED'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("invitedBy", invitedBy));
        return updated == 1;
    }

    @Override
    public boolean incrementAuthVersion(Long projectId, Long memberId) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_project_members
            SET messaging_episode_started_at = CASE
                    WHEN messaging_episode_auth_version <> auth_version
                    THEN CURRENT_TIMESTAMP(6)
                    ELSE messaging_episode_started_at
                END,
                messaging_episode = messaging_episode + CASE
                    WHEN messaging_episode_auth_version <> auth_version THEN 1 ELSE 0
                END,
                messaging_episode_auth_version = auth_version + 1,
                auth_version = auth_version + 1
            WHERE project_id = :projectId
              AND id = :memberId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId));
        return updated == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean updateUnitAndIncrementAuthVersion(Long projectId, Long memberId, Long unitId) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_project_members
            SET unit_id = :unitId,
                messaging_episode_started_at = CASE
                    WHEN messaging_episode_auth_version <> auth_version
                    THEN CURRENT_TIMESTAMP(6)
                    ELSE messaging_episode_started_at
                END,
                messaging_episode = messaging_episode + CASE
                    WHEN messaging_episode_auth_version <> auth_version THEN 1 ELSE 0
                END,
                messaging_episode_auth_version = auth_version + 1,
                auth_version = auth_version + 1
            WHERE project_id = :projectId
              AND id = :memberId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("unitId", unitId));
        return updated == 1;
    }

    private List<ProjectMembership> findByProjectAndUser(Long projectId, Long userId) {
        return jdbcTemplate.query("""
            SELECT id, project_id, user_id, unit_id, member_type, status,
                   auth_version, invited_by, joined_at
            FROM collab_project_members
            WHERE project_id = :projectId
              AND user_id = :userId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId), ROW_MAPPER);
    }

    private static ProjectMembership map(ResultSet resultSet, int rowNum) throws SQLException {
        return new ProjectMembership(
            resultSet.getLong("id"),
            resultSet.getLong("project_id"),
            resultSet.getLong("user_id"),
            (Long) resultSet.getObject("unit_id"),
            ProjectMembership.MemberType.valueOf(resultSet.getString("member_type")),
            ProjectMembership.Status.valueOf(resultSet.getString("status")),
            resultSet.getLong("auth_version"),
            (Long) resultSet.getObject("invited_by"),
            resultSet.getTimestamp("joined_at").toInstant()
        );
    }
}
