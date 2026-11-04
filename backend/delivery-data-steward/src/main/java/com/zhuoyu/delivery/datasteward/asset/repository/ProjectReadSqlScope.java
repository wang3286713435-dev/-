package com.zhuoyu.delivery.datasteward.asset.repository;

import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/** Explicit SQL template used only by read methods with an application-authorized project scope. */
public final class ProjectReadSqlScope {
    private ProjectReadSqlScope() {}

    public static MapSqlParameterSource parameters(Long userId, List<Long> authorizedProjectIds) {
        var parameters = new MapSqlParameterSource("userId", userId);
        if (authorizedProjectIds != null) {
            parameters.addValue("authorizedProjectIds", authorizedProjectIds.isEmpty()
                ? List.of(-1L) : List.copyOf(authorizedProjectIds));
        }
        return parameters;
    }

    public static String sql(String template, MapSqlParameterSource parameters) {
        // The projection is a query relation, never a persisted role or membership grant.
        String relation = parameters.hasValue("authorizedProjectIds") ? """
            (SELECT :userId AS user_id, scoped.id AS project_id, 0 AS deleted
             FROM core_projects scoped
             WHERE scoped.id IN (:authorizedProjectIds) AND scoped.deleted = 0
               AND scoped.status = 'ACTIVE' AND COALESCE(scoped.asset_status, 'ACTIVE') <> 'ARCHIVED')
            """ : "core_user_project_roles";
        return template.replace("__PROJECT_MEMBERSHIP__", relation);
    }
}
