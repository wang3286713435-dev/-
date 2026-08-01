package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.collaboration.identity.repository.ProviderIdentityBindingRepository;
import com.zhuoyu.delivery.core.user.repository.EmployeeManagementRepository;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.auth.CollaborationMobileIdentityStore;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class MobileActivePhoneIdentityMysqlIntegrationTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "MOBILE_ACTIVE_PHONE_TEST_URL", matches = ".+")
    void deletedHistoryIsIgnoredWithoutMovingItsProjectAuthorizations() {
        MysqlFixture fixture = fixture();
        migrate(fixture);
        JdbcTemplate jdbc = fixture.jdbc();
        EmployeeManagementRepository employees = fixture.employees();

        Long historicalId = employees.insertEmployee(
            "mobile.phone.employee",
            "18923457656",
            "{noop}historical",
            "历史员工",
            "交付部",
            null,
            1L
        );
        employees.softDeleteUser(historicalId, 1L);
        jdbc.update("""
            INSERT INTO core_user_project_roles (
                user_id, project_id, role_id, grant_source, created_by, updated_by, deleted
            ) VALUES (?, 1, 1, 'SYSTEM_SUPER_ADMIN', 1, 1, 0)
            """, historicalId);
        Long currentId = employees.insertEmployee(
            "mobile.phone.employee",
            "18923457656",
            "{noop}current",
            "当前员工",
            "交付部",
            null,
            1L
        );

        var matched = fixture.identityStore().findByEquivalentPhone("+8618923457656");

        assertThat(matched).hasValueSatisfying(employee -> assertThat(employee.userId()).isEqualTo(currentId));
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM core_user_project_roles
            WHERE user_id = ? AND deleted = 0
            """, historicalId)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM core_user_project_roles
            WHERE user_id = ? AND deleted = 0
            """, currentId)).isZero();
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM core_users
            WHERE id = ? AND deleted = 1 AND status = 'DISABLED'
            """, historicalId)).isEqualTo(1);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MOBILE_ACTIVE_PHONE_TEST_URL", matches = ".+")
    void equivalentCurrentActiveEmployeesFailClosed() {
        MysqlFixture fixture = fixture();
        migrate(fixture);
        EmployeeManagementRepository employees = fixture.employees();
        employees.insertEmployee(
            "mobile.phone.conflict.a",
            "+8613800138000",
            "{noop}first",
            "冲突员工甲",
            "项目部",
            null,
            1L
        );
        employees.insertEmployee(
            "mobile.phone.conflict.b",
            "13800138000",
            "{noop}second",
            "冲突员工乙",
            "项目部",
            null,
            1L
        );

        assertThatThrownBy(() -> fixture.identityStore().findByEquivalentPhone("+8613800138000"))
            .isInstanceOfSatisfying(BusinessException.class, exception -> {
                assertThat(exception.getCode()).isEqualTo("MOBILE_IDENTITY_PHONE_CONFLICT");
                assertThat(exception.getStatus().value()).isEqualTo(409);
            });
    }

    private static MysqlFixture fixture() {
        return new MysqlFixture(
            requiredEnvironment("MOBILE_ACTIVE_PHONE_TEST_URL"),
            requiredEnvironment("MOBILE_ACTIVE_PHONE_TEST_USERNAME"),
            requiredEnvironment("MOBILE_ACTIVE_PHONE_TEST_PASSWORD")
        );
    }

    private static void migrate(MysqlFixture fixture) {
        Flyway.configure()
            .dataSource(fixture.url(), fixture.username(), fixture.password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private record MysqlFixture(String url, String username, String password) {

        DriverManagerDataSource dataSource() {
            return new DriverManagerDataSource(url, username, password);
        }

        JdbcTemplate jdbc() {
            return new JdbcTemplate(dataSource());
        }

        NamedParameterJdbcTemplate namedJdbc() {
            return new NamedParameterJdbcTemplate(dataSource());
        }

        EmployeeManagementRepository employees() {
            return new EmployeeManagementRepository(namedJdbc());
        }

        CollaborationMobileIdentityStore identityStore() {
            NamedParameterJdbcTemplate jdbc = namedJdbc();
            return new CollaborationMobileIdentityStore(
                new ProviderIdentityBindingRepository(jdbc),
                new UserAccountRepository(jdbc),
                jdbc,
                Clock.systemUTC()
            );
        }
    }
}
