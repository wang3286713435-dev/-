package com.zhuoyu.delivery.collaboration.project.repository;

import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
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
public class JdbcProjectSpaceRepository implements ProjectSpaceRepository {

    private static final RowMapper<ProjectSpace> ROW_MAPPER = JdbcProjectSpaceRepository::map;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcProjectSpaceRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public boolean insertIfAbsent(Long projectId, Long initializedBy) {
        int inserted = jdbcTemplate.update("""
            INSERT IGNORE INTO collab_project_spaces (
                project_id, status, initialized_by
            ) VALUES (
                :projectId, 'ACTIVE', :initializedBy
            )
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("initializedBy", initializedBy));
        return inserted == 1;
    }

    @Override
    public Optional<ProjectSpace> findByProjectId(Long projectId) {
        List<ProjectSpace> rows = jdbcTemplate.query("""
            SELECT id, project_id, status, initialized_by, initialized_at
            FROM collab_project_spaces
            WHERE project_id = :projectId
            """, new MapSqlParameterSource("projectId", projectId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ProjectSpace> findByProjectIdForUpdate(Long projectId) {
        List<ProjectSpace> rows = jdbcTemplate.query("""
            SELECT id, project_id, status, initialized_by, initialized_at
            FROM collab_project_spaces
            WHERE project_id = :projectId
            FOR UPDATE
            """, new MapSqlParameterSource("projectId", projectId), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    private static ProjectSpace map(ResultSet resultSet, int rowNum) throws SQLException {
        return new ProjectSpace(
            resultSet.getLong("id"),
            resultSet.getLong("project_id"),
            ProjectSpace.Status.valueOf(resultSet.getString("status")),
            resultSet.getLong("initialized_by"),
            resultSet.getTimestamp("initialized_at").toInstant()
        );
    }
}
