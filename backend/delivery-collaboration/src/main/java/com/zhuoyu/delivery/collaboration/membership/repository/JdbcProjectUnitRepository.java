package com.zhuoyu.delivery.collaboration.membership.repository;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectUnit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcProjectUnitRepository implements ProjectUnitRepository {

    private static final RowMapper<ProjectUnit> ROW_MAPPER = JdbcProjectUnitRepository::map;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcProjectUnitRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ProjectUnit create(
        Long projectId,
        String code,
        String name,
        ProjectUnit.Type type,
        Long createdBy
    ) {
        var keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update("""
            INSERT INTO collab_units (
                project_id, code, name, unit_type, status, created_by
            ) VALUES (
                :projectId, :code, :name, :unitType, 'ACTIVE', :createdBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("code", code)
            .addValue("name", name)
            .addValue("unitType", type.name())
            .addValue("createdBy", createdBy), keyHolder, new String[] {"id"});
        Long unitId = Objects.requireNonNull(keyHolder.getKey(), "project unit id").longValue();
        return new ProjectUnit(
            unitId,
            projectId,
            code,
            name,
            type,
            ProjectUnit.Status.ACTIVE
        );
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ProjectUnit> findByProjectAndIdForUpdate(Long projectId, Long unitId) {
        List<ProjectUnit> rows = jdbcTemplate.query("""
            SELECT id, project_id, code, name, unit_type, status
            FROM collab_units
            WHERE project_id = :projectId
              AND id = :unitId
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("unitId", unitId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean update(Long projectId, Long unitId, String name, ProjectUnit.Type type) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_units
            SET name = :name,
                unit_type = :unitType
            WHERE project_id = :projectId
              AND id = :unitId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("unitId", unitId)
            .addValue("name", name)
            .addValue("unitType", type.name()));
        return updated == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean disable(Long projectId, Long unitId) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_units
            SET status = 'DISABLED'
            WHERE project_id = :projectId
              AND id = :unitId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("unitId", unitId));
        return updated == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UnitUsage lockUsage(Long projectId, Long unitId) {
        List<Long> memberIds = jdbcTemplate.query("""
            SELECT id
            FROM collab_project_members
            WHERE project_id = :projectId
              AND unit_id = :unitId
              AND status = 'ACTIVE'
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("unitId", unitId),
            (resultSet, rowNum) -> resultSet.getLong("id"));
        List<Long> invitationIds = jdbcTemplate.query("""
            SELECT id
            FROM collab_web_invitations
            WHERE project_id = :projectId
              AND unit_id = :unitId
              AND status = 'ISSUED'
              AND activated_at IS NULL
              AND revoked_at IS NULL
              AND expires_at > CURRENT_TIMESTAMP
            ORDER BY id
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("unitId", unitId),
            (resultSet, rowNum) -> resultSet.getLong("id"));
        return new UnitUsage(!memberIds.isEmpty(), !invitationIds.isEmpty());
    }

    private static ProjectUnit map(ResultSet resultSet, int rowNum) throws SQLException {
        return new ProjectUnit(
            resultSet.getLong("id"),
            resultSet.getLong("project_id"),
            resultSet.getString("code"),
            resultSet.getString("name"),
            ProjectUnit.Type.valueOf(resultSet.getString("unit_type")),
            ProjectUnit.Status.valueOf(resultSet.getString("status"))
        );
    }
}
