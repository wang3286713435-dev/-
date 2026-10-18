package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.integration.collaboration.MasterDataEngineeringTreeGateway;
import com.zhuoyu.delivery.masterdata.section.domain.SectionNode;
import com.zhuoyu.delivery.masterdata.section.repository.SectionNodeRepository;
import java.util.List;
import org.junit.jupiter.api.Test;

class MasterDataEngineeringTreeGatewayTest {

    @Test
    void mapsOnlyRepositoryProjectRowsAndBuildsHumanReadablePathsWithoutInternalIds() {
        SectionNodeRepository repository = mock(SectionNodeRepository.class);
        when(repository.findByProject(503L)).thenReturn(List.of(
            node(1L, null, "ROOT", "105 项目", 0, "/1", "ACTIVE"),
            node(10L, 1L, "BASEMENT", "地下室", 1, "/1/10", "ACTIVE"),
            node(11L, 10L, "MEP", "机电", 2, "/1/10/11", "ACTIVE")
        ));

        var result = new MasterDataEngineeringTreeGateway(repository).findByProjectId(503L);

        assertThat(result).extracting("resourceProjectId").containsOnly(503L);
        assertThat(result).extracting("pathLabel")
            .containsExactly("105 项目", "地下室", "地下室 / 机电")
            .allMatch(label -> !label.toString().contains("/1/"));
    }

    private static SectionNode node(
        Long id,
        Long parentId,
        String code,
        String name,
        int level,
        String path,
        String status
    ) {
        return new SectionNode(id, 503L, parentId, code, name, level, path, level, status);
    }
}
