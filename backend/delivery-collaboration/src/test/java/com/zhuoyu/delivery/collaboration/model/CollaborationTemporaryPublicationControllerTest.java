package com.zhuoyu.delivery.collaboration.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.CreateTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.DeleteTemporaryPublicationResult;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.RenewTemporaryPublicationRequest;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationItem;
import com.zhuoyu.delivery.collaboration.model.TemporaryModelPublicationDtos.TemporaryPublicationListResponse;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CollaborationTemporaryPublicationControllerTest {

    private static final ProjectPermission BIM_VIEW =
        new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private static final Instant EXPIRES = Instant.parse("2026-12-23T00:00:00Z");

    private final WorkspaceAccessService access = mock(WorkspaceAccessService.class);
    private final CollaborationTemporaryPublicationGateway gateway =
        mock(CollaborationTemporaryPublicationGateway.class);
    private CollaborationTemporaryPublicationController controller;

    @BeforeEach
    void setUp() {
        var service = new CollaborationTemporaryPublicationService(access, gateway);
        controller = new CollaborationTemporaryPublicationController(service);
    }

    @Test
    void allowsInternalProjectMemberToListCreateExtendAndRepublish() {
        when(access.requireAccess(505L, "ws-tok", BIM_VIEW)).thenReturn(
            new WorkspaceAccessContext(1L, 81L, 505L, 9L, MemberType.INTERNAL, 1L, EXPIRES)
        );
        var listResp = new TemporaryPublicationListResponse("505", "viewer-0.4.0", List.of(), List.of(), List.of(),
            true, "本机轻量化引擎运行中");
        when(gateway.list(81L, 505L)).thenReturn(listResp);
        var item = sampleItem("PUBLISHED");
        var createReq = new CreateTemporaryPublicationRequest("cfh_1", "crh_1", 7, true);
        when(gateway.create(81L, 505L, createReq)).thenReturn(item);
        var renewReq = new RenewTemporaryPublicationRequest(30, false);
        when(gateway.extend(81L, 505L, "tpub_1", renewReq)).thenReturn(item);
        when(gateway.republish(81L, 505L, "tpub_1", renewReq)).thenReturn(item);
        var deleteRes = new DeleteTemporaryPublicationResult("tpub_1", true, true, "已删除");
        when(gateway.delete(81L, 505L, "tpub_1")).thenReturn(deleteRes);

        var actualList = controller.list(505L, "ws-tok").getBody().data();
        assertThat(actualList).isSameAs(listResp);
        assertThat(actualList.workerAvailable()).isTrue();
        assertThat(actualList.workerStatusMessage()).isEqualTo("本机轻量化引擎运行中");
        assertThat(controller.create(505L, "ws-tok", createReq).getBody().data()).isSameAs(item);
        assertThat(controller.extend(505L, "tpub_1", "ws-tok", renewReq).getBody().data()).isSameAs(item);
        assertThat(controller.republish(505L, "tpub_1", "ws-tok", renewReq).getBody().data()).isSameAs(item);
        assertThat(controller.delete(505L, "tpub_1", "ws-tok").getBody().data()).isSameAs(deleteRes);

        verify(gateway).list(81L, 505L);
        verify(gateway).create(81L, 505L, createReq);
        verify(gateway).extend(81L, 505L, "tpub_1", renewReq);
        verify(gateway).republish(81L, 505L, "tpub_1", renewReq);
        verify(gateway).delete(81L, 505L, "tpub_1");
    }

    @Test
    void blocksExternalMembersFromTemporaryPublicationOperations() {
        when(access.requireAccess(505L, "ws-ext", BIM_VIEW)).thenReturn(
            new WorkspaceAccessContext(2L, 99L, 505L, 12L, MemberType.EXTERNAL, 1L, EXPIRES)
        );

        assertThatThrownBy(() -> controller.list(505L, "ws-ext"))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getCode())
            .isEqualTo("CORE_AUTH_FORBIDDEN");
        verifyNoInteractions(gateway);
    }

    private static TemporaryPublicationItem sampleItem(String stage) {
        String ts = EXPIRES.toString();
        String cleanup = EXPIRES.plusSeconds(86400).toString();
        return new TemporaryPublicationItem(
            "tpub_1", "505", "cfh_1", "crh_1", "demo.ifc", "v1",
            stage, "ready", null, 7, true, true, false,
            "viewer-0.4.0", ts, "https://viewer.zhuoyusmart.top/public/model-preview#t",
            ts, cleanup, ts, ts,
            true, false, true, false
        );
    }
}
