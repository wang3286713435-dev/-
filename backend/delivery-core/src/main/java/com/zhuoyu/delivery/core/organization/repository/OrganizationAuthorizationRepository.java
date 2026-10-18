package com.zhuoyu.delivery.core.organization.repository;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OrganizationAuthorizationRepository {

    private static final String COMPANY_MANAGEMENT = "COMPANY_MANAGEMENT";

    private final NamedParameterJdbcTemplate jdbc;

    public OrganizationAuthorizationRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<OrganizationUnitRecord> findAllOrganizationUnits() {
        return jdbc.query(baseQuery(null) + " ORDER BY organization.name, organization.id",
            new MapSqlParameterSource(), this::map);
    }

    public Optional<OrganizationUnitRecord> findOrganizationUnit(Long organizationUnitId) {
        return jdbc.query(baseQuery("organization.id = :organizationUnitId"),
            new MapSqlParameterSource("organizationUnitId", organizationUnitId),
            this::map).stream().findFirst();
    }

    public Optional<OrganizationUnitRecord> lockOrganizationUnit(Long organizationUnitId) {
        List<Long> locked = jdbc.queryForList("""
            SELECT id
            FROM core_organization_units
            WHERE id = :organizationUnitId
            FOR UPDATE
            """, new MapSqlParameterSource("organizationUnitId", organizationUnitId), Long.class);
        return locked.isEmpty() ? Optional.empty() : findOrganizationUnit(organizationUnitId);
    }

    public List<Long> findDirectActiveMemberUserIds(Long organizationUnitId) {
        return jdbc.queryForList("""
            SELECT employee.id
            FROM core_users employee
            WHERE employee.organization_unit_id = :organizationUnitId
              AND employee.account_type = 'COMPANY'
              AND employee.status = 'ACTIVE'
              AND employee.deleted = 0
            ORDER BY employee.id
            """, new MapSqlParameterSource("organizationUnitId", organizationUnitId), Long.class);
    }

    public boolean setCompanyManagementRole(
        Long organizationUnitId,
        boolean enabled,
        long expectedVersion,
        Long operatorId
    ) {
        Long roleId = companyManagementRoleId();
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("organizationUnitId", organizationUnitId)
            .addValue("systemRoleId", roleId)
            .addValue("expectedVersion", expectedVersion)
            .addValue("operatorId", operatorId);
        if (enabled) {
            if (expectedVersion == 0L) {
                int inserted = jdbc.update("""
                    INSERT INTO core_organization_unit_system_roles (
                        organization_unit_id, system_role_id, assignment_source,
                        row_version, created_by, updated_by, deleted
                    ) VALUES (
                        :organizationUnitId, :systemRoleId, 'SUPER_ADMIN_CONFIGURATION',
                        1, :operatorId, :operatorId, 0
                    )
                    """, parameters);
                return inserted == 1;
            }
            return jdbc.update("""
                UPDATE core_organization_unit_system_roles
                SET deleted = 0,
                    revoked_at = NULL,
                    revoked_by = NULL,
                    updated_by = :operatorId,
                    row_version = row_version + 1
                WHERE organization_unit_id = :organizationUnitId
                  AND system_role_id = :systemRoleId
                  AND deleted = 1
                  AND row_version = :expectedVersion
                """, parameters) == 1;
        }
        if (expectedVersion == 0L) {
            return false;
        }
        return jdbc.update("""
            UPDATE core_organization_unit_system_roles
            SET deleted = 1,
                revoked_at = CURRENT_TIMESTAMP(6),
                revoked_by = :operatorId,
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE organization_unit_id = :organizationUnitId
              AND system_role_id = :systemRoleId
              AND deleted = 0
              AND row_version = :expectedVersion
            """, parameters) == 1;
    }

    private Long companyManagementRoleId() {
        return jdbc.queryForList("""
            SELECT id
            FROM core_system_roles
            WHERE code = :roleCode
              AND deleted = 0
            """, new MapSqlParameterSource("roleCode", COMPANY_MANAGEMENT), Long.class)
            .stream()
            .findFirst()
            .orElseThrow(() -> new BusinessException(
                "CORE_SYSTEM_ROLE_NOT_CONFIGURED",
                "公司管理层角色尚未配置",
                HttpStatus.CONFLICT
            ));
    }

    private static String baseQuery(String predicate) {
        String where = predicate == null ? "\n" : "\nWHERE " + predicate + "\n";
        return """
            SELECT organization.id,
                   organization.code,
                   organization.name,
                   organization.status,
                   COUNT(DISTINCT employee.id) AS active_member_count,
                   CASE WHEN assignment.id IS NOT NULL AND assignment.deleted = 0
                        THEN 1 ELSE 0 END AS management_department,
                   COALESCE(assignment.row_version, 0) AS row_version
            FROM core_organization_units organization
            LEFT JOIN core_system_roles role
              ON role.code = 'COMPANY_MANAGEMENT'
             AND role.deleted = 0
            LEFT JOIN core_organization_unit_system_roles assignment
              ON assignment.organization_unit_id = organization.id
             AND assignment.system_role_id = role.id
            LEFT JOIN core_users employee
              ON employee.organization_unit_id = organization.id
             AND employee.account_type = 'COMPANY'
             AND employee.status = 'ACTIVE'
             AND employee.deleted = 0
            """ + where + """
            GROUP BY organization.id, organization.code, organization.name,
                     organization.status, assignment.id, assignment.deleted,
                     assignment.row_version
            """;
    }

    private OrganizationUnitRecord map(java.sql.ResultSet resultSet, int rowNum)
        throws java.sql.SQLException {
        return new OrganizationUnitRecord(
            resultSet.getLong("id"),
            resultSet.getString("code"),
            resultSet.getString("name"),
            resultSet.getString("status"),
            resultSet.getInt("active_member_count"),
            resultSet.getBoolean("management_department"),
            resultSet.getLong("row_version")
        );
    }

    public record OrganizationUnitRecord(
        Long organizationUnitId,
        String code,
        String name,
        String status,
        int activeMemberCount,
        boolean managementDepartment,
        long rowVersion
    ) {
    }
}
