package com.zhuoyu.delivery.integration.nas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationResult;
import com.zhuoyu.delivery.collaboration.project.application.ProjectSpaceInitializationService;
import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import com.zhuoyu.delivery.datasteward.asset.application.AssetApplicationService;
import com.zhuoyu.delivery.datasteward.nas.initialization.NasProjectProvisioningPort;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SharedNasProjectProvisioningAdapterTest {
    @Test
    void preparesTheDataHubProjectAndTheSameCollabWorkspaceBeforeReturning() {
        var assets = mock(AssetApplicationService.class);
        var spaces = mock(ProjectSpaceInitializationService.class);
        var prepared = new NasProjectProvisioningPort.PreparedProject(12L, 13L);
        when(assets.createPreparedNasProject(1L, "project", "/isolated/project", 7L)).thenReturn(prepared);
        when(spaces.initialize(12L, 1L)).thenReturn(new ProjectSpaceInitializationResult(
            new ProjectSpace(2L, 12L, ProjectSpace.Status.ACTIVE, 1L, Instant.EPOCH), true, 2));

        var adapter = new SharedNasProjectProvisioningAdapter(assets, spaces);

        assertThat(adapter.create(1L, "project", "/isolated/project", 7L)).isEqualTo(prepared);
        verify(assets).ensurePreparedNasInfrastructure(1L, 12L);
        verify(spaces).initialize(12L, 1L);
    }
}
