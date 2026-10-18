package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class CatalogApplicationServiceSuperAdminFileActionTest {

    @Test
    void exposesEveryFileActionWhenCanonicalAuthorizationAllowsIt() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService authorization = mock(ProjectAuthorizationApplicationService.class);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "SUPER_ADMIN", "Super administrator"
        ));
        when(authorization.isAllowed(org.mockito.ArgumentMatchers.eq(7L),
            org.mockito.ArgumentMatchers.eq(503L), anyString(),
            org.mockito.ArgumentMatchers.eq("PROJECT"))).thenReturn(true);

        CatalogApplicationService service = new CatalogApplicationService(
            mock(BimAssetRepository.class),
            mock(AssetPathMappingRepository.class),
            mock(NamedParameterJdbcTemplate.class),
            mock(SecurityPrincipalAccessor.class),
            mock(AuditLogApplicationService.class),
            projectAccess,
            authorization,
            new FileCapabilityPolicy(),
            mock(LogicalDirectoryRepository.class)
        );

        Set<FileAction> actions = ReflectionTestUtils.invokeMethod(
            service, "grantedFileActions", 7L, 503L
        );

        assertThat(actions).contains(FileAction.values());
    }

    @Test
    void projectRoleCannotReAddActionsRemovedByCanonicalAuthorization() {
        ProjectAccessApplicationService projectAccess = mock(ProjectAccessApplicationService.class);
        ProjectAuthorizationApplicationService authorization = mock(ProjectAuthorizationApplicationService.class);
        when(projectAccess.requireAccessibleProject(7L, 503L)).thenReturn(new AccessibleProject(
            503L, "P503", "Project 503", "BUILDING", "ACTIVE", null,
            "PROJECT_ADMIN", "Project administrator"
        ));

        CatalogApplicationService service = new CatalogApplicationService(
            mock(BimAssetRepository.class),
            mock(AssetPathMappingRepository.class),
            mock(NamedParameterJdbcTemplate.class),
            mock(SecurityPrincipalAccessor.class),
            mock(AuditLogApplicationService.class),
            projectAccess,
            authorization,
            new FileCapabilityPolicy(),
            mock(LogicalDirectoryRepository.class)
        );

        Set<FileAction> actions = ReflectionTestUtils.invokeMethod(
            service, "grantedFileActions", 7L, 503L
        );

        assertThat(actions).containsExactly(FileAction.VIEW);
    }
}
