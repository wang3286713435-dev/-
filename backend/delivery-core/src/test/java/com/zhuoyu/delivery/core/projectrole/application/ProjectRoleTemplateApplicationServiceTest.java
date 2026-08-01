package com.zhuoyu.delivery.core.projectrole.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.projectrole.dto.ProjectPermissionResponse;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateResponse;
import com.zhuoyu.delivery.core.projectrole.repository.ProjectRoleTemplateRepository;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectRoleTemplateApplicationServiceTest {

    @Mock
    private ProjectRoleTemplateRepository repository;

    @Mock
    private SystemRoleApplicationService systemRoles;
    @Mock
    private AuditLogApplicationService audit;

    private ProjectRoleTemplateApplicationService service;

    @BeforeEach
    void setUp() {
        service = new ProjectRoleTemplateApplicationService(repository, systemRoles, audit);
    }

    @Test
    void templateCatalogIsAvailableToTheUnifiedManagementRole() {
        when(repository.findTemplates()).thenReturn(List.of());

        assertThat(service.listTemplates(7L)).isEmpty();

        verify(systemRoles).requireManagement(7L);
    }

    @Test
    void roleCodeIsNormalizedBeforeDetailLookup() {
        ProjectRoleTemplateResponse expected = new ProjectRoleTemplateResponse(
            "BIM_LEAD",
            "BIM 负责人",
            "管理模型版本与轻量化",
            "SYSTEM_DEFAULT",
            "ACTIVE",
            true,
            20,
            List.of(),
            0L
        );
        when(repository.findTemplate("BIM_LEAD")).thenReturn(Optional.of(expected));

        assertThat(service.getTemplate(7L, " bim_lead ")).isEqualTo(expected);

        verify(systemRoles).requireManagement(7L);
    }

    @Test
    void missingTemplateReturnsStableNotFoundCode() {
        when(repository.findTemplate("UNKNOWN")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getTemplate(7L, "unknown"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_PROJECT_ROLE_TEMPLATE_NOT_FOUND");
    }

    @Test
    void permissionCatalogUsesTheSameManagementBoundary() {
        ProjectPermissionResponse permission = new ProjectPermissionResponse(
            "DATA_STEWARD_FILE_READ",
            "查看文件资源",
            "data-steward",
            "DATA_STEWARD_FILE_READ"
        );
        when(repository.findPermissions()).thenReturn(List.of(permission));

        assertThat(service.listPermissions(7L)).containsExactly(permission);

        verify(systemRoles).requireManagement(7L);
    }
}
