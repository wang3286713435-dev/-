package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.user.application.EmployeeManagementApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos.TemporaryWorkspace;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class TemporaryWorkspaceGatewayAdapterTest {
    @Test
    @SuppressWarnings("unchecked")
    void replayUsesTheExistingReadyWorkspaceWithoutCreatingResources() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var assets = mock(AssetApplicationService.class);
        var spaces = mock(ProjectSpaceInitializationService.class);
        var roles = mock(SystemRoleApplicationService.class);
        var employees = mock(EmployeeManagementApplicationService.class);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
            .thenReturn(List.of(new TemporaryWorkspace(503L, "TEMPORARY", "Design", "READY")));
        var gateway = new TemporaryWorkspaceGatewayAdapter(jdbc, assets, spaces, roles, employees);

        var result = gateway.create(7L, "request-1", "Design");

        assertThat(result.reused()).isTrue();
        assertThat(result.workspace().projectId()).isEqualTo(503L);
        verify(roles).lockSuperAdminManagementWrite(7L, List.of());
        verify(roles).lockSuperAdminProjectMutation();
        verifyNoInteractions(assets, spaces, employees);
    }
}
