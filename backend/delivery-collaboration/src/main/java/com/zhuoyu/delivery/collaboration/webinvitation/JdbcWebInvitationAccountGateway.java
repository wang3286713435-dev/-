package com.zhuoyu.delivery.collaboration.webinvitation;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcWebInvitationAccountGateway implements WebInvitationAccountGateway {

    private static final Set<String> FORBIDDEN_EXTERNAL_ROLES = Set.of("PROJECT_OWNER", "PROJECT_ADMIN");

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final AuthorizationMutationLockService authorizationLocks;

    public JdbcWebInvitationAccountGateway(
        NamedParameterJdbcTemplate jdbcTemplate,
        AuthorizationMutationLockService authorizationLocks
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.authorizationLocks = authorizationLocks;
    }

    @Override
    public Optional<ExistingAccount> findByNormalizedPhone(String normalizedPhone) {
        String legacyPhone = normalizedPhone != null
            && normalizedPhone.startsWith("+86")
            && normalizedPhone.length() == 14
            ? normalizedPhone.substring(3)
            : normalizedPhone;
        return jdbcTemplate.query("""
            SELECT id, password_hash, status, account_type
            FROM core_users
            WHERE deleted = 0
              AND phone_number IN (:normalizedPhone, :legacyPhone)
            """, new MapSqlParameterSource()
            .addValue("normalizedPhone", normalizedPhone)
            .addValue("legacyPhone", legacyPhone),
            (resultSet, rowNum) -> new ExistingAccount(
                resultSet.getLong("id"),
                resultSet.getString("password_hash"),
                resultSet.getString("status"),
                resultSet.getString("account_type")
            )).stream().findFirst();
    }

    @Override
    public Optional<ExistingAccount> lockByIdAndNormalizedPhoneForActivation(
        Long userId,
        String normalizedPhone
    ) {
        String legacyPhone = normalizedPhone != null
            && normalizedPhone.startsWith("+86")
            && normalizedPhone.length() == 14
            ? normalizedPhone.substring(3)
            : normalizedPhone;
        return jdbcTemplate.query("""
            SELECT id, password_hash, status, account_type
            FROM core_users
            WHERE id = :userId
              AND deleted = 0
              AND phone_number IN (:normalizedPhone, :legacyPhone)
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("normalizedPhone", normalizedPhone)
            .addValue("legacyPhone", legacyPhone),
            (resultSet, rowNum) -> new ExistingAccount(
                resultSet.getLong("id"),
                resultSet.getString("password_hash"),
                resultSet.getString("status"),
                resultSet.getString("account_type")
            )).stream().findFirst();
    }

    @Override
    public Long createExternalAccount(NewExternalAccount account) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO core_users (
                username, phone_number, password_hash, display_name,
                status, account_type, created_by, updated_by, deleted
            ) VALUES (
                :username, :phoneNumber, :passwordHash, :displayName,
                'ACTIVE', 'COLLAB_EXTERNAL', :createdBy, :createdBy, 0
            )
            """, new MapSqlParameterSource()
            .addValue("username", account.username())
            .addValue("phoneNumber", account.phoneNumber())
            .addValue("passwordHash", account.passwordHash())
            .addValue("displayName", account.displayName())
            .addValue("createdBy", account.createdBy()), keyHolder, new String[] {"id"});
        return requiredKey(keyHolder, "external user");
    }

    @Override
    public void ensureProjectViewerAccess(Long userId, Long projectId, Long actorUserId) {
        Long viewerRoleId = jdbcTemplate.query("""
            SELECT id
            FROM core_roles
            WHERE code = 'PROJECT_VIEWER'
              AND deleted = 0
            """, new MapSqlParameterSource(),
            (resultSet, rowNum) -> resultSet.getLong("id"))
            .stream()
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Core PROJECT_VIEWER role is not configured"));
        authorizationLocks.lockInvitationProjectRoleGrant(
            userId,
            projectId,
            viewerRoleId
        );
        var parameters = new MapSqlParameterSource()
            .addValue("userId", userId)
            .addValue("projectId", projectId)
            .addValue("roleId", viewerRoleId)
            .addValue("actorUserId", actorUserId);
        jdbcTemplate.update("""
            UPDATE core_user_project_roles
            SET deleted = 1,
                updated_by = :actorUserId
            WHERE user_id = :userId
              AND project_id = :projectId
              AND role_id <> :roleId
              AND deleted = 0
            """, parameters);
        int restored = jdbcTemplate.update("""
            UPDATE core_user_project_roles
            SET deleted = 0,
                updated_by = :actorUserId
            WHERE user_id = :userId
              AND project_id = :projectId
              AND role_id = :roleId
            """, parameters);
        if (restored == 0) {
            jdbcTemplate.update("""
                INSERT INTO core_user_project_roles (
                    user_id, project_id, role_id, created_by, updated_by, deleted
                ) VALUES (
                    :userId, :projectId, :roleId, :actorUserId, :actorUserId, 0
                )
                """, parameters);
        }
    }

    @Override
    public Long upsertExternalMember(Long projectId, Long userId, Long unitId, Long invitedBy) {
        List<Long> memberIds = jdbcTemplate.query("""
            SELECT id
            FROM collab_project_members
            WHERE project_id = :projectId
              AND user_id = :userId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId),
            (resultSet, rowNum) -> resultSet.getLong("id"));
        if (!memberIds.isEmpty()) {
            Long memberId = memberIds.getFirst();
            jdbcTemplate.update("""
            UPDATE collab_project_members
            SET unit_id = :unitId,
                member_type = 'EXTERNAL',
                status = 'ACTIVE',
                messaging_episode_auth_version = auth_version + 1,
                auth_version = auth_version + 1,
                messaging_episode = messaging_episode + 1,
                messaging_episode_started_at = CURRENT_TIMESTAMP(6),
                invited_by = :invitedBy,
                    disabled_at = NULL
                WHERE project_id = :projectId
                  AND id = :memberId
                """, new MapSqlParameterSource()
                .addValue("projectId", projectId)
                .addValue("memberId", memberId)
                .addValue("unitId", unitId)
                .addValue("invitedBy", invitedBy));
            return memberId;
        }
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_project_members (
                public_id, project_id, user_id, unit_id, member_type, status,
                auth_version, invited_by
            ) VALUES (
                CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16)))),
                :projectId, :userId, :unitId, 'EXTERNAL', 'ACTIVE',
                1, :invitedBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("userId", userId)
            .addValue("unitId", unitId)
            .addValue("invitedBy", invitedBy), keyHolder, new String[] {"id"});
        return requiredKey(keyHolder, "collaboration member");
    }

    @Override
    public void replaceMemberRole(Long projectId, Long memberId, Long roleId, Long assignedBy) {
        RoleGrant role = jdbcTemplate.query("""
            SELECT r.code,
                   EXISTS (
                       SELECT 1
                       FROM collab_role_permissions rp
                       WHERE rp.project_id = r.project_id
                         AND rp.role_id = r.id
                         AND UPPER(rp.module_code) = 'TEAM'
                         AND UPPER(rp.action_code) <> 'VIEW'
                   ) AS team_manage_allowed
            FROM collab_roles r
            WHERE r.project_id = :projectId
              AND r.id = :roleId
              AND r.status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("roleId", roleId),
            (resultSet, rowNum) -> new RoleGrant(
                resultSet.getString("code"),
                resultSet.getBoolean("team_manage_allowed")
            ))
            .stream()
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Invitation role is not active in this project"));
        if (FORBIDDEN_EXTERNAL_ROLES.contains(role.code()) || role.teamManagementAllowed()) {
            throw new IllegalStateException("External member cannot receive a project-owner role");
        }
        jdbcTemplate.update("""
            DELETE FROM collab_member_roles
            WHERE project_id = :projectId
              AND member_id = :memberId
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId));
        jdbcTemplate.update("""
            INSERT INTO collab_member_roles (
                project_id, member_id, role_id, assigned_by
            ) VALUES (
                :projectId, :memberId, :roleId, :assignedBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("roleId", roleId)
            .addValue("assignedBy", assignedBy));
    }

    private static Long requiredKey(GeneratedKeyHolder keyHolder, String target) {
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("Insert did not return id for " + target);
        }
        return key.longValue();
    }

    private record RoleGrant(String code, boolean teamManagementAllowed) {
    }
}
