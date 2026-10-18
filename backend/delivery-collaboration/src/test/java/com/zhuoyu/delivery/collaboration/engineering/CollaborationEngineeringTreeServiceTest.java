package com.zhuoyu.delivery.collaboration.engineering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

class CollaborationEngineeringTreeServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String WORKSPACE_TOKEN = "workspace-token";
    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);

    private WorkspaceAccessService workspaceAccess;
    private EngineeringTreeGateway gateway;
    private CollaborationEngineeringTreeService service;
    private WorkspaceAccessContext context;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        gateway = mock(EngineeringTreeGateway.class);
        service = new CollaborationEngineeringTreeService(workspaceAccess, gateway);
        context = new WorkspaceAccessContext(
            101L,
            7L,
            PROJECT_ID,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            Instant.parse("2026-07-21T08:00:00Z")
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, BIM_VIEW)).thenReturn(context);
    }

    @Test
    void onlyAutomaticRootReturnsEmptyAfterWorkspaceAuthorization() {
        when(gateway.findByProjectId(PROJECT_ID)).thenReturn(List.of(
            node(1L, null, PROJECT_ID, "ROOT", "工程根节点", "工程根节点", "ACTIVE", false)
        ));

        assertThat(service.getTree(PROJECT_ID, WORKSPACE_TOKEN)).isEmpty();

        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, BIM_VIEW);
        order.verify(gateway).findByProjectId(PROJECT_ID);
        order.verify(workspaceAccess).requireResourceProject(context, PROJECT_ID);
        order.verifyNoMoreInteractions();
    }

    @Test
    void activeNonDeletedBusinessNodesAreReturnedAsANestedTreeWithoutRoot() {
        when(gateway.findByProjectId(PROJECT_ID)).thenReturn(List.of(
            node(1L, null, PROJECT_ID, "ROOT", "工程根节点", "工程根节点", "ACTIVE", false),
            node(10L, 1L, PROJECT_ID, "B2", "B2", "B2", "ACTIVE", false),
            node(11L, 10L, PROJECT_ID, "STRUCTURE", "结构", "B2 / 结构", "ACTIVE", false),
            node(12L, 10L, PROJECT_ID, "MEP", "机电", "B2 / 机电", "DISABLED", false),
            node(13L, 10L, PROJECT_ID, "ARCH", "建筑", "B2 / 建筑", "ACTIVE", true)
        ));

        assertThat(service.getTree(PROJECT_ID, WORKSPACE_TOKEN)).containsExactly(
            new EngineeringTreeDtos.Node(
                10L,
                null,
                "B2",
                "B2",
                "B2",
                List.of(new EngineeringTreeDtos.Node(
                    11L,
                    10L,
                    "STRUCTURE",
                    "结构",
                    "B2 / 结构",
                    List.of()
                ))
            )
        );
    }

    @Test
    void oneCrossProjectNodeFailsTheWholeTreeClosedEvenWhenItWouldBeFilteredOut() {
        when(gateway.findByProjectId(PROJECT_ID)).thenReturn(List.of(
            node(1L, null, PROJECT_ID, "ROOT", "工程根节点", "工程根节点", "ACTIVE", false),
            node(99L, 1L, 999L, "DELETED", "他项目节点", "他项目节点", "DISABLED", true)
        ));
        when(workspaceAccess.requireResourceProject(context, 999L)).thenThrow(new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        ));

        assertThatThrownBy(() -> service.getTree(PROJECT_ID, WORKSPACE_TOKEN))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    private static EngineeringTreeGateway.Node node(
        Long id,
        Long parentId,
        Long resourceProjectId,
        String code,
        String name,
        String pathLabel,
        String status,
        boolean deleted
    ) {
        return new EngineeringTreeGateway.Node(
            id,
            parentId,
            resourceProjectId,
            code,
            name,
            pathLabel,
            status,
            deleted
        );
    }
}
