package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CatalogApplicationServiceGrantMultiplicityTest {

    @Test
    void projectCatalogCountsEachFileOnceWhenUserHasMultipleActiveGrants() {
        NamedParameterJdbcTemplate jdbc = testDatabase();
        JdbcTemplate schema = jdbc.getJdbcTemplate();
        schema.update("INSERT INTO core_projects (id, code, name, deleted) VALUES (503, 'P503', 'Project 503', 0)");
        schema.update("INSERT INTO core_user_project_roles (user_id, project_id, role_id, grant_source, deleted) VALUES (7, 503, 1, 'MANUAL', 0)");
        schema.update("INSERT INTO core_user_project_roles (user_id, project_id, role_id, grant_source, deleted) VALUES (7, 503, 1, 'SYSTEM_SUPER_ADMIN', 0)");
        schema.update("INSERT INTO data_file_resources (id, project_id, size_bytes, deleted) VALUES (11, 503, 1024, 0)");

        var projects = service(jdbc).listCatalogProjects(7L, null);

        assertThat(projects).singleElement().satisfies(project -> {
            assertThat(project.fileCount()).isEqualTo(1);
            assertThat(project.totalSizeBytes()).isEqualTo(1024L);
        });
    }

    private static NamedParameterJdbcTemplate testDatabase() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:catalog-grants-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(255) NOT NULL,
                project_stage VARCHAR(64),
                asset_source VARCHAR(64),
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE core_user_project_roles (
                id BIGINT AUTO_INCREMENT PRIMARY KEY,
                user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                grant_source VARCHAR(32) NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        jdbc.execute("""
            CREATE TABLE data_file_resources (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                size_bytes BIGINT NOT NULL,
                deleted TINYINT NOT NULL DEFAULT 0
            )
            """);
        return new NamedParameterJdbcTemplate(dataSource);
    }

    private static CatalogApplicationService service(NamedParameterJdbcTemplate jdbc) {
        return new CatalogApplicationService(
            mock(BimAssetRepository.class),
            mock(AssetPathMappingRepository.class),
            jdbc,
            mock(SecurityPrincipalAccessor.class),
            mock(AuditLogApplicationService.class),
            mock(ProjectAccessApplicationService.class),
            mock(ProjectAuthorizationApplicationService.class),
            new FileCapabilityPolicy(),
            mock(LogicalDirectoryRepository.class)
        );
    }
}
