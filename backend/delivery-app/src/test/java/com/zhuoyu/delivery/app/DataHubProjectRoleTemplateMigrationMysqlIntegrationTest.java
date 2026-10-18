package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class DataHubProjectRoleTemplateMigrationMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC1_FRESH_URL", matches = ".+")
    void freshV1ToV66CreatesProtectedTemplatesAliasesAndScopedPermissions() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC1_FRESH_URL");
        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM flyway_schema_history
                WHERE version = '66' AND success = 1
                """)).isEqualTo(1);
            assertThat(queryString(connection, """
                SELECT GROUP_CONCAT(code ORDER BY sort_order SEPARATOR ',')
                FROM core_roles
                WHERE template_type = 'SYSTEM_DEFAULT'
                  AND template_status = 'ACTIVE'
                  AND is_protected = 1
                  AND deleted = 0
                """)).isEqualTo(
                    "PROJECT_OWNER,BIM_LEAD,DELIVERY_MEMBER,PARTICIPANT,OBSERVER"
                );
            assertThat(queryString(connection, """
                SELECT GROUP_CONCAT(
                    CONCAT(alias_code, '>', canonical_role_code)
                    ORDER BY alias_code SEPARATOR ','
                )
                FROM core_role_aliases
                WHERE deleted = 0
                """)).isEqualTo(
                    "DELIVERY_ENGINEER>DELIVERY_MEMBER," +
                    "DOCUMENT_CONTROLLER>DELIVERY_MEMBER," +
                    "PROJECT_ADMIN>PROJECT_OWNER," +
                    "PROJECT_VIEWER>OBSERVER"
                );
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM core_role_permissions assignment
                JOIN core_roles role ON role.id = assignment.role_id
                WHERE role.code IN (
                    'PROJECT_OWNER', 'BIM_LEAD', 'DELIVERY_MEMBER',
                    'PARTICIPANT', 'OBSERVER'
                )
                  AND assignment.deleted = 0
                """)).isGreaterThan(0);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM core_role_permissions assignment
                JOIN core_roles role ON role.id = assignment.role_id
                JOIN core_permissions permission ON permission.id = assignment.permission_id
                WHERE role.code = 'PARTICIPANT'
                  AND assignment.data_scope = 'SELF'
                  AND permission.code IN (
                      'DATA_STEWARD_FILE_MANAGE',
                      'DATA_STEWARD_FIELD_UPLOAD',
                      'VISUALIZATION_LIGHTWEIGHT_REQUEST'
                  )
                  AND assignment.deleted = 0
                """)).isGreaterThan(0);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM core_role_permissions assignment
                JOIN core_roles role ON role.id = assignment.role_id
                JOIN core_permissions permission ON permission.id = assignment.permission_id
                WHERE role.code = 'OBSERVER'
                  AND permission.code = 'DATA_STEWARD_FIELD_UPLOAD'
                  AND assignment.deleted = 0
                """)).isZero();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AUTH_RBAC1_UPGRADE_URL", matches = ".+")
    void v65ToV66PreservesEveryExistingUserProjectRoleAssignment() throws Exception {
        String url = requiredEnvironment("AUTH_RBAC1_UPGRADE_URL");
        migrate(url, "65");

        List<String> assignmentsBefore;
        try (Connection connection = connection(url)) {
            assignmentsBefore = assignmentSnapshot(connection);
        }

        migrate(url, null);

        try (Connection connection = connection(url)) {
            assertThat(assignmentSnapshot(connection)).isEqualTo(assignmentsBefore);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM core_roles
                WHERE code IN ('PROJECT_ADMIN', 'DELIVERY_ENGINEER', 'PROJECT_VIEWER')
                  AND template_type = 'LEGACY'
                  AND template_status = 'ACTIVE'
                  AND is_protected = 1
                  AND deleted = 0
                """)).isEqualTo(3);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM core_role_aliases
                WHERE deleted = 0
                """)).isEqualTo(4);
        }
    }

    private static List<String> assignmentSnapshot(Connection connection) throws SQLException {
        List<String> snapshot = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("""
                 SELECT id, user_id, project_id, role_id, grant_source,
                        created_by, updated_by, deleted
                 FROM core_user_project_roles
                 ORDER BY id
                 """)) {
            while (resultSet.next()) {
                snapshot.add(String.join("|",
                    String.valueOf(resultSet.getLong("id")),
                    String.valueOf(resultSet.getLong("user_id")),
                    String.valueOf(resultSet.getLong("project_id")),
                    String.valueOf(resultSet.getLong("role_id")),
                    resultSet.getString("grant_source"),
                    nullableLong(resultSet, "created_by"),
                    nullableLong(resultSet, "updated_by"),
                    String.valueOf(resultSet.getInt("deleted"))
                ));
            }
        }
        return snapshot;
    }

    private static String nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? "NULL" : String.valueOf(value);
    }

    private static void migrate(String url, String target) {
        var configuration = Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("AUTH_RBAC1_TEST_USERNAME"),
                requiredEnvironment("AUTH_RBAC1_TEST_PASSWORD")
            )
            .locations("classpath:db/migration")
            .cleanDisabled(true);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(
            url,
            requiredEnvironment("AUTH_RBAC1_TEST_USERNAME"),
            requiredEnvironment("AUTH_RBAC1_TEST_PASSWORD")
        );
    }

    private static int queryInt(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
