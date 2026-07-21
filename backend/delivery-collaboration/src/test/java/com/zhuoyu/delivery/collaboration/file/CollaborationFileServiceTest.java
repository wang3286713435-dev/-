package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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

class CollaborationFileServiceTest {

    private static final Long PROJECT_ID = 503L;
    private static final String WORKSPACE_TOKEN = "workspace-token";
    private static final ProjectPermission FILE_VIEW =
        new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);

    private WorkspaceAccessService workspaceAccess;
    private SharedFileGateway gateway;
    private CollaborationFileService service;
    private WorkspaceAccessContext context;

    @BeforeEach
    void setUp() {
        workspaceAccess = mock(WorkspaceAccessService.class);
        gateway = mock(SharedFileGateway.class);
        service = new CollaborationFileService(workspaceAccess, gateway);
        context = new WorkspaceAccessContext(
            101L,
            7L,
            PROJECT_ID,
            81L,
            ProjectMembership.MemberType.INTERNAL,
            4L,
            Instant.parse("2026-07-21T08:00:00Z")
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_VIEW)).thenReturn(context);
    }

    @Test
    void authorizesBeforeReadingAndReturnsOnlyTheFrozenSummaryFields() {
        when(gateway.findByProjectId(PROJECT_ID)).thenReturn(List.of(
            file(PROJECT_ID, 71L, "结构模型.rvt", "MODEL", "application/octet-stream", 4096L, 701L),
            file(PROJECT_ID, 72L, "设计说明.pdf", "DOCUMENT", "application/pdf", 2048L, null)
        ));

        assertThat(service.listFiles(PROJECT_ID, WORKSPACE_TOKEN)).containsExactly(
            new FileDtos.CollaborationFileSummary(
                71L,
                "结构模型.rvt",
                "MODEL",
                "application/octet-stream",
                4096L,
                701L
            ),
            new FileDtos.CollaborationFileSummary(
                72L,
                "设计说明.pdf",
                "DOCUMENT",
                "application/pdf",
                2048L,
                null
            )
        );

        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_VIEW);
        order.verify(gateway).findByProjectId(PROJECT_ID);
        order.verify(workspaceAccess, times(2)).requireResourceProject(context, PROJECT_ID);
        order.verifyNoMoreInteractions();
    }

    @Test
    void emptyProjectFileListIsNormalAfterAuthorization() {
        when(gateway.findByProjectId(PROJECT_ID)).thenReturn(List.of());

        assertThat(service.listFiles(PROJECT_ID, WORKSPACE_TOKEN)).isEmpty();

        InOrder order = inOrder(workspaceAccess, gateway);
        order.verify(workspaceAccess).requireAccess(PROJECT_ID, WORKSPACE_TOKEN, FILE_VIEW);
        order.verify(gateway).findByProjectId(PROJECT_ID);
        order.verifyNoMoreInteractions();
    }

    @Test
    void oneCrossProjectFileFailsTheWholeResponseClosed() {
        when(gateway.findByProjectId(PROJECT_ID)).thenReturn(List.of(
            file(999L, 71L, "他项目模型.rvt", "MODEL", "application/octet-stream", 4096L, 701L)
        ));
        when(workspaceAccess.requireResourceProject(context, 999L)).thenThrow(new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        ));

        assertThatThrownBy(() -> service.listFiles(PROJECT_ID, WORKSPACE_TOKEN))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("COLLAB_RESOURCE_NOT_FOUND");
    }

    private static SharedFileGateway.FileResource file(
        Long projectId,
        Long fileId,
        String originalName,
        String fileKind,
        String mimeType,
        long sizeBytes,
        Long currentRevisionId
    ) {
        return new SharedFileGateway.FileResource(
            projectId,
            fileId,
            originalName,
            fileKind,
            mimeType,
            sizeBytes,
            currentRevisionId
        );
    }
}
