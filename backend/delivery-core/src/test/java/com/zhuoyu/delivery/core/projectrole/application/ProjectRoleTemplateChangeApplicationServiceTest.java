package com.zhuoyu.delivery.core.projectrole.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateChangeItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplatePermissionItem;
import com.zhuoyu.delivery.core.projectrole.dto.ProjectRoleTemplateResponse;
import com.zhuoyu.delivery.core.projectrole.repository.ProjectRoleTemplateRepository;
import com.zhuoyu.delivery.core.projectrole.repository.ProjectRoleTemplateRepository.TemplateVersionRecord;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectRoleTemplateChangeApplicationServiceTest {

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
    void newCustomTemplateIsPreparedWithAProviderNeutralVersionZeroTarget() {
        var change = new ProjectRoleTemplateChangeItem(
            "site_reviewer",
            "现场复核员",
            "查看现场交付资料",
            "ACTIVE",
            List.of(new ProjectRoleTemplatePermissionItem(
                "DATA_STEWARD_FILE_READ",
                "PROJECT"
            ))
        );
        when(repository.findTemplateVersion("SITE_REVIEWER")).thenReturn(Optional.empty());
        when(repository.findPermissionIds(List.of("DATA_STEWARD_FILE_READ")))
            .thenReturn(Map.of("DATA_STEWARD_FILE_READ", 7L));

        var prepared = service.prepareChange(1L, change);

        assertThat(prepared.targetVersion()).isZero();
        assertThat(prepared.change().code()).isEqualTo("SITE_REVIEWER");
        assertThat(prepared.summary().targetType()).isEqualTo("ROLE_TEMPLATE");
        assertThat(prepared.summary().roleCodes()).containsExactly("SITE_REVIEWER");
        verify(systemRoles).requireManagement(1L);
    }

    @Test
    void protectedDefaultTemplateCannotBeEdited() {
        var change = new ProjectRoleTemplateChangeItem(
            "PROJECT_OWNER",
            "被篡改的负责人",
            null,
            "DISABLED",
            List.of()
        );
        when(repository.findTemplateVersion("PROJECT_OWNER")).thenReturn(Optional.of(
            new TemplateVersionRecord(
                10L,
                "PROJECT_OWNER",
                "项目负责人",
                "SYSTEM_DEFAULT",
                "ACTIVE",
                true,
                3L
            )
        ));

        assertThatThrownBy(() -> service.prepareChange(1L, change))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_ROLE_TEMPLATE_PROTECTED");
    }

    @Test
    void staleTemplateVersionFailsClosedBeforeAnyMutation() {
        var change = new ProjectRoleTemplateChangeItem(
            "SITE_REVIEWER",
            "现场复核员",
            null,
            "ACTIVE",
            List.of(new ProjectRoleTemplatePermissionItem(
                "DATA_STEWARD_FILE_READ",
                "PROJECT"
            ))
        );
        var prepared = new PreparedProjectRoleTemplateChange(
            20L,
            2L,
            change,
            Map.of("DATA_STEWARD_FILE_READ", 7L),
            List.of(9L),
            "digest",
            org.mockito.Mockito.mock(com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary.class)
        );
        when(repository.findAssignedUserIds("SITE_REVIEWER")).thenReturn(List.of(9L));
        when(repository.lockTemplate("SITE_REVIEWER")).thenReturn(Optional.of(
            new TemplateVersionRecord(
                20L,
                "SITE_REVIEWER",
                "现场复核员",
                "CUSTOM",
                "ACTIVE",
                false,
                3L
            )
        ));

        assertThatThrownBy(() -> service.applyChange(1L, prepared, 2L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_AUTHORIZATION_VERSION_CONFLICT");

        verify(repository, never()).updateCustomTemplate(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong()
        );
    }

    @Test
    void updateRevokesEveryAssignedUsersSessionAfterTheAtomicWrite() {
        var change = new ProjectRoleTemplateChangeItem(
            "SITE_REVIEWER",
            "现场复核员",
            "复核现场资料",
            "ACTIVE",
            List.of(new ProjectRoleTemplatePermissionItem(
                "DATA_STEWARD_FILE_READ",
                "PROJECT"
            ))
        );
        var prepared = new PreparedProjectRoleTemplateChange(
            20L,
            2L,
            change,
            Map.of("DATA_STEWARD_FILE_READ", 7L),
            List.of(9L, 10L),
            "digest",
            org.mockito.Mockito.mock(com.zhuoyu.delivery.core.user.dto.AuthorizationChangeSummary.class)
        );
        var current = new TemplateVersionRecord(
            20L,
            "SITE_REVIEWER",
            "现场复核员",
            "CUSTOM",
            "ACTIVE",
            false,
            2L
        );
        when(repository.findAssignedUserIds("SITE_REVIEWER"))
            .thenReturn(List.of(9L, 10L));
        when(repository.lockTemplate("SITE_REVIEWER")).thenReturn(Optional.of(current));
        when(repository.findTemplate("SITE_REVIEWER")).thenReturn(Optional.of(
            org.mockito.Mockito.mock(ProjectRoleTemplateResponse.class)
        ));

        service.applyChange(1L, prepared, 2L);

        verify(systemRoles).lockRoleTemplateWrite(1L, List.of(9L, 10L));
        verify(repository).updateCustomTemplate(20L, change, 2L, 1L);
        verify(repository).replacePermissions(20L, change.permissions(), prepared.permissionIds(), 1L);
        verify(systemRoles).invalidateAuthorizationSessions(
            9L,
            1L,
            "PROJECT_ROLE_TEMPLATE_CHANGED"
        );
        verify(systemRoles).invalidateAuthorizationSessions(
            10L,
            1L,
            "PROJECT_ROLE_TEMPLATE_CHANGED"
        );
    }
}
