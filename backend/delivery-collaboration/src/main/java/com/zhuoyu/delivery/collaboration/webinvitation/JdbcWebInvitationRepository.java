package com.zhuoyu.delivery.collaboration.webinvitation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcWebInvitationRepository implements WebInvitationRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcWebInvitationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public boolean isActiveProjectOwner(Long projectId, Long actorUserId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM collab_project_members m
            JOIN collab_member_roles mr
              ON mr.project_id = m.project_id
             AND mr.member_id = m.id
            JOIN collab_roles r
              ON r.project_id = mr.project_id
             AND r.id = mr.role_id
            WHERE m.project_id = :projectId
              AND m.user_id = :actorUserId
              AND m.status = 'ACTIVE'
              AND r.status = 'ACTIVE'
              AND r.code = 'PROJECT_OWNER'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("actorUserId", actorUserId), Integer.class);
        return count != null && count > 0;
    }

    @Override
    public Optional<AssignableRole> findAssignableRole(Long projectId, Long roleId) {
        return jdbcTemplate.query("""
            SELECT r.id,
                   r.code,
                   r.name,
                   EXISTS (
                       SELECT 1
                       FROM collab_role_permissions rp
                       WHERE rp.project_id = r.project_id
                         AND rp.role_id = r.id
                         AND UPPER(rp.module_code) = 'TEAM'
                         AND UPPER(rp.action_code) <> 'VIEW'
                   ) AS team_manage_allowed,
                   EXISTS (
                       SELECT 1
                       FROM collab_role_permissions rp
                       WHERE rp.project_id = r.project_id
                         AND rp.role_id = r.id
                         AND UPPER(rp.data_scope) NOT IN ('SELF', 'SHARED')
                   ) AS restricted_data_scope_present
            FROM collab_roles r
            WHERE r.project_id = :projectId
              AND r.id = :roleId
              AND r.status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId),
            (resultSet, rowNum) -> new AssignableRole(
                resultSet.getLong("id"),
                resultSet.getString("code"),
                resultSet.getString("name"),
                resultSet.getBoolean("team_manage_allowed"),
                resultSet.getBoolean("restricted_data_scope_present")
            )).stream().findFirst();
    }

    @Override
    public boolean isAssignableUnit(Long projectId, Long unitId) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM collab_units
            WHERE project_id = :projectId
              AND id = :unitId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("unitId", unitId), Integer.class);
        return count != null && count == 1;
    }

    @Override
    public Long insert(NewInvitation invitation) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_web_invitations (
                token_hash, project_id, invitee_name, phone_hash, phone_masked,
                unit_id, role_id, status, expires_at, created_by
            ) VALUES (
                :tokenHash, :projectId, :inviteeName, :phoneHash, :phoneMasked,
                :unitId, :roleId, 'ISSUED', :expiresAt, :createdBy
            )
            """, new MapSqlParameterSource()
            .addValue("tokenHash", invitation.tokenHash())
            .addValue("projectId", invitation.projectId())
            .addValue("inviteeName", invitation.inviteeName())
            .addValue("phoneHash", invitation.phoneHash())
            .addValue("phoneMasked", invitation.phoneMasked())
            .addValue("unitId", invitation.unitId())
            .addValue("roleId", invitation.roleId())
            .addValue("expiresAt", Timestamp.from(invitation.expiresAt()))
            .addValue("createdBy", invitation.createdBy()), keyHolder, new String[] {"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Web invitation insert did not return an id");
        }
        return key.longValue();
    }

    @Override
    public Optional<InvitationPreview> findPreviewByTokenHash(String tokenHash) {
        return jdbcTemplate.query("""
            SELECT i.project_id,
                   p.name AS project_name,
                   i.invitee_name,
                   i.phone_masked,
                   u.name AS unit_name,
                   r.name AS role_name,
                   i.expires_at
            FROM collab_web_invitations i
            JOIN core_projects p ON p.id = i.project_id
            JOIN collab_roles r
              ON r.project_id = i.project_id
             AND r.id = i.role_id
            LEFT JOIN collab_units u
              ON u.project_id = i.project_id
             AND u.id = i.unit_id
            WHERE i.token_hash = :tokenHash
              AND i.status = 'ISSUED'
              AND i.activated_at IS NULL
              AND i.revoked_at IS NULL
            """, new MapSqlParameterSource("tokenHash", tokenHash),
            (resultSet, rowNum) -> new InvitationPreview(
                resultSet.getLong("project_id"),
                resultSet.getString("project_name"),
                resultSet.getString("invitee_name"),
                resultSet.getString("phone_masked"),
                resultSet.getString("unit_name"),
                resultSet.getString("role_name"),
                timestampToInstant(resultSet.getTimestamp("expires_at"))
            )).stream().findFirst();
    }

    @Override
    public Optional<ActivationInvitation> findForUpdate(String tokenHash) {
        return jdbcTemplate.query("""
            SELECT i.id,
                   i.project_id,
                   p.name AS project_name,
                   i.invitee_name,
                   i.phone_hash,
                   i.unit_id,
                   i.role_id,
                   r.code AS role_code,
                   EXISTS (
                       SELECT 1
                       FROM collab_role_permissions rp
                       WHERE rp.project_id = i.project_id
                         AND rp.role_id = i.role_id
                         AND UPPER(rp.module_code) = 'TEAM'
                         AND UPPER(rp.action_code) <> 'VIEW'
                   ) AS team_manage_allowed,
                   EXISTS (
                       SELECT 1
                       FROM collab_role_permissions rp
                       WHERE rp.project_id = i.project_id
                         AND rp.role_id = i.role_id
                         AND UPPER(rp.data_scope) NOT IN ('SELF', 'SHARED')
                   ) AS restricted_data_scope_present,
                   i.status,
                   i.expires_at,
                   i.created_by
            FROM collab_web_invitations i
            JOIN core_projects p ON p.id = i.project_id
            JOIN collab_roles r
              ON r.project_id = i.project_id
             AND r.id = i.role_id
             AND r.status = 'ACTIVE'
            WHERE i.token_hash = :tokenHash
            FOR UPDATE
            """, new MapSqlParameterSource("tokenHash", tokenHash),
            (resultSet, rowNum) -> new ActivationInvitation(
                resultSet.getLong("id"),
                resultSet.getLong("project_id"),
                resultSet.getString("project_name"),
                resultSet.getString("invitee_name"),
                resultSet.getString("phone_hash"),
                (Long) resultSet.getObject("unit_id"),
                resultSet.getLong("role_id"),
                resultSet.getString("role_code"),
                resultSet.getString("status"),
                timestampToInstant(resultSet.getTimestamp("expires_at")),
                resultSet.getLong("created_by"),
                resultSet.getBoolean("team_manage_allowed"),
                resultSet.getBoolean("restricted_data_scope_present")
            )).stream().findFirst();
    }

    @Override
    public boolean markActivated(Long projectId, Long invitationId, Long targetUserId, Instant activatedAt) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_web_invitations
            SET status = 'ACTIVATED',
                target_user_id = :targetUserId,
                activated_at = :activatedAt
            WHERE project_id = :projectId
              AND id = :invitationId
              AND status = 'ISSUED'
              AND activated_at IS NULL
              AND revoked_at IS NULL
              AND expires_at > :activatedAt
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("invitationId", invitationId)
            .addValue("targetUserId", targetUserId)
            .addValue("activatedAt", Timestamp.from(activatedAt)));
        return updated == 1;
    }

    @Override
    public boolean revoke(Long projectId, Long invitationId, Instant revokedAt) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_web_invitations
            SET status = 'REVOKED',
                revoked_at = :revokedAt
            WHERE project_id = :projectId
              AND id = :invitationId
              AND status = 'ISSUED'
              AND activated_at IS NULL
              AND revoked_at IS NULL
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("invitationId", invitationId)
            .addValue("revokedAt", Timestamp.from(revokedAt)));
        return updated == 1;
    }

    @Override
    public List<ManagementInvitation> findAllByProject(Long projectId) {
        return jdbcTemplate.query("""
            SELECT i.id,
                   i.invitee_name,
                   i.phone_masked,
                   u.name AS unit_name,
                   r.name AS role_name,
                   i.status,
                   i.expires_at,
                   i.activated_at,
                   i.revoked_at,
                   i.created_at
            FROM collab_web_invitations i
            JOIN collab_roles r
              ON r.project_id = i.project_id
             AND r.id = i.role_id
            LEFT JOIN collab_units u
              ON u.project_id = i.project_id
             AND u.id = i.unit_id
            WHERE i.project_id = :projectId
            ORDER BY i.id DESC
            """, new MapSqlParameterSource("projectId", projectId),
            (resultSet, rowNum) -> new ManagementInvitation(
                resultSet.getLong("id"),
                resultSet.getString("invitee_name"),
                resultSet.getString("phone_masked"),
                resultSet.getString("unit_name"),
                resultSet.getString("role_name"),
                resultSet.getString("status"),
                timestampToInstant(resultSet.getTimestamp("expires_at")),
                timestampToInstant(resultSet.getTimestamp("activated_at")),
                timestampToInstant(resultSet.getTimestamp("revoked_at")),
                timestampToInstant(resultSet.getTimestamp("created_at"))
            ));
    }

    private static Instant timestampToInstant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
