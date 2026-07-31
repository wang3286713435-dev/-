package com.zhuoyu.delivery.mobile.registration;

import com.zhuoyu.delivery.mobile.api.MobileDtos.ProjectRoleAssignmentRequest;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationOptionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.RegistrationProjectOptionDto;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcMobileRegistrationAdminStore implements MobileRegistrationAdminStore {

    private static final Set<String> APPROVABLE_ROLES = Set.of(
        "PROJECT_VIEWER",
        "DELIVERY_ENGINEER",
        "PROJECT_ADMIN"
    );

    private final NamedParameterJdbcTemplate jdbc;
    private final AuthorizationMutationLockService authorizationLocks;

    public JdbcMobileRegistrationAdminStore(
        NamedParameterJdbcTemplate jdbc,
        AuthorizationMutationLockService authorizationLocks
    ) {
        this.jdbc = jdbc;
        this.authorizationLocks = authorizationLocks;
    }

    @Override
    public Optional<OperatorRecord> findOperator(Long operatorId) {
        return jdbc.query("""
            SELECT id, username
            FROM core_users
            WHERE id = :operatorId
              AND status = 'ACTIVE'
              AND account_type = 'COMPANY'
              AND deleted = 0
            """, new MapSqlParameterSource("operatorId", operatorId), (rs, rowNum) ->
            new OperatorRecord(rs.getLong("id"), rs.getString("username"))).stream().findFirst();
    }

    @Override
    public Optional<ApprovalRecord> findForUpdate(Long registrationId) {
        return jdbc.query("""
            SELECT id, provider, tenant_key, subject_hash, phone_number,
                   real_name, nickname, department_application, password_hash, state, submitted_at
            FROM mobile_employee_registrations
            WHERE id = :registrationId
            FOR UPDATE
            """, new MapSqlParameterSource("registrationId", registrationId), (rs, rowNum) -> new ApprovalRecord(
                rs.getLong("id"),
                rs.getString("provider"),
                rs.getString("tenant_key"),
                rs.getString("subject_hash"),
                rs.getString("phone_number"),
                rs.getString("real_name"),
                rs.getString("nickname"),
                rs.getString("department_application"),
                rs.getString("password_hash"),
                rs.getString("state"),
                rs.getTimestamp("submitted_at").toInstant()
            )).stream().findFirst();
    }

    @Override
    public ApprovalSelection validateApprovalSelections(
        Long organizationUnitId,
        Long positionId,
        List<ProjectRoleAssignmentRequest> assignments
    ) {
        String organizationName = activeName(
            "core_organization_units",
            organizationUnitId,
            "MOBILE_REGISTRATION_ORGANIZATION_INVALID",
            "组织单元不存在或已停用"
        );
        String positionName = activeName(
            "core_positions",
            positionId,
            "MOBILE_REGISTRATION_POSITION_INVALID",
            "岗位不存在或已停用"
        );
        for (ProjectRoleAssignmentRequest assignment : assignments) {
            List<String> roleCodes = jdbc.query("""
                SELECT r.code
                FROM core_projects p
                JOIN core_roles r ON r.id = :roleId AND r.deleted = 0
                WHERE p.id = :projectId
                  AND p.deleted = 0
                  AND p.status = 'ACTIVE'
                  AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
                """, new MapSqlParameterSource()
                .addValue("projectId", assignment.projectId())
                .addValue("roleId", assignment.roleId()), (rs, rowNum) -> rs.getString("code"));
            if (roleCodes.size() != 1 || !APPROVABLE_ROLES.contains(roleCodes.getFirst())) {
                throw new BusinessException(
                    "MOBILE_REGISTRATION_PROJECT_ROLE_INVALID",
                    "项目或项目角色不可用",
                    HttpStatus.BAD_REQUEST
                );
            }
        }
        return new ApprovalSelection(organizationName, positionName);
    }

    @Override
    public Long insertEmployee(NewEmployee command) {
        var keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO core_users (
                username, phone_number, password_hash, display_name, nickname,
                department_name, organization_unit_id, position_id, position_name,
                phone_verified_at, status, account_type, created_by, updated_by
            ) VALUES (
                :username, :phoneNumber, :passwordHash, :realName, :nickname,
                :organizationName, :organizationUnitId, :positionId, :positionName,
                :now, 'ACTIVE', 'COMPANY', :operatorId, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("username", command.username())
            .addValue("phoneNumber", command.phoneNumber())
            .addValue("passwordHash", command.passwordHash())
            .addValue("realName", command.realName())
            .addValue("nickname", command.nickname())
            .addValue("organizationName", command.organizationName())
            .addValue("organizationUnitId", command.organizationUnitId())
            .addValue("positionId", command.positionId())
            .addValue("positionName", command.positionName())
            .addValue("now", Timestamp.from(command.now()))
            .addValue("operatorId", command.operatorId()), keyHolder, new String[] {"id"});
        return Objects.requireNonNull(keyHolder.getKey(), "employee id").longValue();
    }

    @Override
    public void lockApprovalAuthorization(
        List<ProjectRoleAssignmentRequest> assignments
    ) {
        authorizationLocks.lockProjectRoleCreationPrerequisites(
            assignments.stream().map(ProjectRoleAssignmentRequest::projectId).toList(),
            assignments.stream().map(ProjectRoleAssignmentRequest::roleId).toList()
        );
    }

    @Override
    public void insertProjectAssignments(
        Long employeeId,
        List<ProjectRoleAssignmentRequest> assignments,
        Long operatorId
    ) {
        for (ProjectRoleAssignmentRequest assignment : assignments) {
            jdbc.update("""
                INSERT INTO core_user_project_roles (
                    user_id, project_id, role_id, created_by, updated_by, deleted
                ) VALUES (
                    :userId, :projectId, :roleId, :operatorId, :operatorId, 0
                )
                """, new MapSqlParameterSource()
                .addValue("userId", employeeId)
                .addValue("projectId", assignment.projectId())
                .addValue("roleId", assignment.roleId())
                .addValue("operatorId", operatorId));
        }
    }

    @Override
    public void bindWechatIdentity(
        String tenantKey,
        String subjectHash,
        Long employeeId,
        Long operatorId,
        Instant now
    ) {
        jdbc.update("""
            INSERT INTO collab_provider_identity_bindings (
                provider, tenant_key, subject_hash, user_id, bound_via,
                status, last_seen_at, created_by
            ) VALUES (
                'WECHAT_MINIPROGRAM', :tenantKey, :subjectHash, :userId, 'REGISTRATION_APPROVAL',
                'ACTIVE', :now, :operatorId
            )
            """, new MapSqlParameterSource()
            .addValue("tenantKey", tenantKey)
            .addValue("subjectHash", subjectHash)
            .addValue("userId", employeeId)
            .addValue("now", Timestamp.from(now))
            .addValue("operatorId", operatorId));
    }

    @Override
    public void markApproved(
        Long registrationId,
        Long employeeId,
        Long organizationUnitId,
        Long positionId,
        Long operatorId,
        Instant now
    ) {
        int updated = jdbc.update("""
            UPDATE mobile_employee_registrations
            SET state = 'APPROVED',
                approved_user_id = :employeeId,
                organization_unit_id = :organizationUnitId,
                position_id = :positionId,
                decided_by = :operatorId,
                decided_at = :now
            WHERE id = :registrationId AND state = 'PENDING'
            """, decisionParameters(registrationId, operatorId, now)
            .addValue("employeeId", employeeId)
            .addValue("organizationUnitId", organizationUnitId)
            .addValue("positionId", positionId));
        requireSingleDecision(updated);
    }

    @Override
    public void markRejected(Long registrationId, String reason, Long operatorId, Instant now) {
        int updated = jdbc.update("""
            UPDATE mobile_employee_registrations
            SET state = 'REJECTED',
                rejection_reason = :reason,
                decided_by = :operatorId,
                decided_at = :now
            WHERE id = :registrationId AND state = 'PENDING'
            """, decisionParameters(registrationId, operatorId, now).addValue("reason", reason));
        requireSingleDecision(updated);
    }

    @Override
    public List<ApprovalRecord> list(String state, Long afterId, int limit) {
        return jdbc.query("""
            SELECT id, provider, tenant_key, subject_hash, phone_number,
                   real_name, nickname, department_application, password_hash, state, submitted_at
            FROM mobile_employee_registrations
            WHERE state = :state
              AND (:afterId IS NULL OR id < :afterId)
            ORDER BY id DESC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("state", state)
            .addValue("afterId", afterId)
            .addValue("limit", limit), (rs, rowNum) -> new ApprovalRecord(
                rs.getLong("id"), rs.getString("provider"), rs.getString("tenant_key"),
                rs.getString("subject_hash"), rs.getString("phone_number"), rs.getString("real_name"),
                rs.getString("nickname"), rs.getString("department_application"), rs.getString("password_hash"),
                rs.getString("state"), rs.getTimestamp("submitted_at").toInstant()
            ));
    }

    @Override
    public List<RegistrationOptionDto> organizationOptions() {
        return options("core_organization_units");
    }

    @Override
    public List<RegistrationOptionDto> positionOptions() {
        return options("core_positions");
    }

    @Override
    public List<RegistrationProjectOptionDto> projectOptions() {
        List<RegistrationOptionDto> roles = jdbc.query("""
            SELECT id, code, name
            FROM core_roles
            WHERE deleted = 0 AND code IN ('PROJECT_VIEWER', 'DELIVERY_ENGINEER', 'PROJECT_ADMIN')
            ORDER BY id
            """, new MapSqlParameterSource(), (rs, rowNum) -> new RegistrationOptionDto(
                rs.getLong("id"), rs.getString("code"), rs.getString("name")
            ));
        return jdbc.query("""
            SELECT id, code, name
            FROM core_projects
            WHERE deleted = 0
              AND status = 'ACTIVE'
              AND COALESCE(asset_status, 'ACTIVE') <> 'ARCHIVED'
            ORDER BY id
            """, new MapSqlParameterSource(), (rs, rowNum) -> new RegistrationProjectOptionDto(
                rs.getLong("id"), rs.getString("code"), rs.getString("name"), roles
            ));
    }

    private List<RegistrationOptionDto> options(String table) {
        String sql = "SELECT id, code, name FROM " + table + " WHERE status = 'ACTIVE' ORDER BY id";
        return jdbc.query(sql, new MapSqlParameterSource(), (rs, rowNum) ->
            new RegistrationOptionDto(rs.getLong("id"), rs.getString("code"), rs.getString("name")));
    }

    private String activeName(String table, Long id, String code, String message) {
        String sql = "SELECT name FROM " + table + " WHERE id = :id AND status = 'ACTIVE'";
        return jdbc.query(sql, new MapSqlParameterSource("id", id), (rs, rowNum) -> rs.getString("name"))
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(code, message, HttpStatus.BAD_REQUEST));
    }

    private MapSqlParameterSource decisionParameters(Long registrationId, Long operatorId, Instant now) {
        return new MapSqlParameterSource()
            .addValue("registrationId", registrationId)
            .addValue("operatorId", operatorId)
            .addValue("now", Timestamp.from(now));
    }

    private void requireSingleDecision(int updated) {
        if (updated != 1) {
            throw new BusinessException(
                "MOBILE_REGISTRATION_ALREADY_DECIDED",
                "员工注册申请已完成处理",
                HttpStatus.CONFLICT
            );
        }
    }
}
