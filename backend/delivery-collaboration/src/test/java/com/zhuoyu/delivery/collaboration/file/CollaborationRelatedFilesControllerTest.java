package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CollaborationRelatedFilesControllerTest {

    private static final Long PROJECT_ID = 505L;
    private static final String FILE_ID = "cfh_11111111-1111-1111-1111-111111111111";
    private static final String PEER_ID = "cfh_22222222-2222-2222-2222-222222222222";
    private static final ProjectPermission FILE_VIEW = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission FILE_UPLOAD = new ProjectPermission("FILE", "UPLOAD", DataScope.PROJECT);

    private final WorkspaceAccessService workspaceAccess = mock(WorkspaceAccessService.class);
    private final ProjectRoleRepository projectRoles = mock(ProjectRoleRepository.class);
    private final RelatedFilesGateway gateway = mock(RelatedFilesGateway.class);
    private final CollaborationRelatedFilesService service =
        new CollaborationRelatedFilesService(workspaceAccess, projectRoles, gateway);
    private final CollaborationRelatedFilesController controller =
        new CollaborationRelatedFilesController(service);

    @Test
    void listsRelatedFilesWithEditableFlagDerivedFromInternalUploadPermission() throws Exception {
        when(workspaceAccess.requireAccess(PROJECT_ID, "ws", FILE_VIEW))
            .thenReturn(new WorkspaceAccessContext(1L, 81L, PROJECT_ID, 9L, MemberType.INTERNAL, 1, Instant.now().plusSeconds(60)));
        when(projectRoles.findEffectivePermissions(PROJECT_ID, 9L))
            .thenReturn(List.of(FILE_VIEW, FILE_UPLOAD));
        when(gateway.list(PROJECT_ID, FILE_ID, true, 20, null)).thenReturn(
            new RelatedFilesGateway.RelatedFilesPage(
                true,
                List.of(new RelatedFilesGateway.RelatedFileLink(PEER_ID, "结构.ifc", "根目录 / 模型")),
                "ufc_next"
            )
        );

        var mvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mvc.perform(get("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files", PROJECT_ID, FILE_ID)
                .header(CollaborationController.SESSION_HEADER, "ws"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.editable").value(true))
            .andExpect(jsonPath("$.data.files[0].fileId").value(PEER_ID))
            .andExpect(jsonPath("$.data.files[0].name").value("结构.ifc"))
            .andExpect(jsonPath("$.data.files[0].locationLabel").value("根目录 / 模型"))
            .andExpect(jsonPath("$.data.nextCursor").value("ufc_next"));
    }

    @Test
    void readOnlyOrExternalMemberReceivesEditableFalseAndCannotMutate() throws Exception {
        when(workspaceAccess.requireAccess(PROJECT_ID, "ext", FILE_VIEW))
            .thenReturn(new WorkspaceAccessContext(2L, 99L, PROJECT_ID, 12L, MemberType.EXTERNAL, 1, Instant.now().plusSeconds(60)));
        when(gateway.list(PROJECT_ID, FILE_ID, false, 50, "ufc_cur")).thenReturn(
            new RelatedFilesGateway.RelatedFilesPage(false, List.of(), null)
        );
        when(workspaceAccess.requireAccess(PROJECT_ID, "ext", FILE_UPLOAD))
            .thenReturn(new WorkspaceAccessContext(2L, 99L, PROJECT_ID, 12L, MemberType.EXTERNAL, 1, Instant.now().plusSeconds(60)));

        var mvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mvc.perform(get("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files", PROJECT_ID, FILE_ID)
                .header(CollaborationController.SESSION_HEADER, "ext")
                .param("limit", "100")
                .param("cursor", "ufc_cur"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.editable").value(false));

        mvc.perform(post("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files/{relatedFileId}/add",
                    PROJECT_ID, FILE_ID, PEER_ID)
                .header(CollaborationController.SESSION_HEADER, "ext"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FILE_ACTION_FORBIDDEN"));
    }

    @Test
    void rejectsSelfLinkWith400BeforeCallingGateway() throws Exception {
        when(workspaceAccess.requireAccess(PROJECT_ID, "ws", FILE_UPLOAD))
            .thenReturn(new WorkspaceAccessContext(1L, 81L, PROJECT_ID, 9L, MemberType.INTERNAL, 1, Instant.now().plusSeconds(60)));

        var mvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mvc.perform(post("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files/{relatedFileId}/add",
                    PROJECT_ID, FILE_ID, FILE_ID)
                .header(CollaborationController.SESSION_HEADER, "ws"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("FILE_ACCESS_CONTEXT_INVALID"));

        verifyNoInteractions(gateway);

        assertThatThrownBy(() -> service.remove(PROJECT_ID, "ws", FILE_ID, FILE_ID))
            .isInstanceOfSatisfying(BusinessException.class, failure -> {
                assertThat(failure.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(failure.getCode()).isEqualTo("FILE_ACCESS_CONTEXT_INVALID");
            });
    }

    @Test
    void addAndRemoveDelegateToGatewayForInternalUploader() throws Exception {
        when(workspaceAccess.requireAccess(PROJECT_ID, "ws", FILE_UPLOAD))
            .thenReturn(new WorkspaceAccessContext(1L, 81L, PROJECT_ID, 9L, MemberType.INTERNAL, 1, Instant.now().plusSeconds(60)));

        var mvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        mvc.perform(post("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files/{relatedFileId}/add",
                    PROJECT_ID, FILE_ID, PEER_ID)
                .header(CollaborationController.SESSION_HEADER, "ws"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"));

        mvc.perform(post("/api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files/{relatedFileId}/remove",
                    PROJECT_ID, FILE_ID, PEER_ID)
                .header(CollaborationController.SESSION_HEADER, "ws"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"));

        verify(gateway).add(PROJECT_ID, FILE_ID, PEER_ID);
        verify(gateway).remove(PROJECT_ID, FILE_ID, PEER_ID);
    }
}
