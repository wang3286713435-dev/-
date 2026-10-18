package com.zhuoyu.delivery.core.project.repository;

/** Single SQL fact source for the user-facing project display code. */
public final class ProjectDisplayCodeSql {

    private ProjectDisplayCodeSql() {
    }

    public static String expression(String tableAlias) {
        if (tableAlias == null || !tableAlias.matches("[A-Za-z][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("invalid project SQL alias");
        }
        return """
            CASE
                WHEN %1$s.project_sequence_no IS NULL THEN %1$s.code
                WHEN %1$s.project_code_prefix IS NULL
                     OR TRIM(%1$s.project_code_prefix) = ''
                    THEN CAST(%1$s.project_sequence_no AS CHAR)
                ELSE CONCAT(
                    TRIM(%1$s.project_code_prefix), '-', %1$s.project_sequence_no
                )
            END
            """.formatted(tableAlias).strip();
    }
}
