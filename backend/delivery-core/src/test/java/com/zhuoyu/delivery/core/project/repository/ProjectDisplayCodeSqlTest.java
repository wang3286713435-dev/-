package com.zhuoyu.delivery.core.project.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ProjectDisplayCodeSqlTest {

    @Test
    void rendersTheSingleAuthoritativeDisplayCodeExpression() {
        String expression = ProjectDisplayCodeSql.expression("project")
            .replaceAll("\\s+", " ");
        assertThat(expression)
            .contains("project.project_sequence_no IS NULL")
            .contains("THEN project.code")
            .contains("CAST(project.project_sequence_no AS CHAR)")
            .contains("TRIM(project.project_code_prefix), '-', project.project_sequence_no");
    }

    @Test
    void rejectsAnUntrustedSqlAlias() {
        assertThatThrownBy(() -> ProjectDisplayCodeSql.expression("project; DROP TABLE core_projects"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
