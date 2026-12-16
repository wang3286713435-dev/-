package com.zhuoyu.delivery.collaboration.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class UnifiedFileCommandServiceIntranetGuardTest {

    private final WorkspaceAccessService access = mock(WorkspaceAccessService.class);
    private final UnifiedFileCommandGateway gateway = mock(UnifiedFileCommandGateway.class);
    private final TemporaryIfcIntranetGuard guard = mock(TemporaryIfcIntranetGuard.class);
    private UnifiedFileCommandService service;

    @BeforeEach
    void setUp() {
        service = new UnifiedFileCommandService(access, gateway);
        service.setTemporaryIfcIntranetGuard(guard);
        when(access.requireAccess(anyLong(), anyString(), any()))
            .thenReturn(new WorkspaceAccessContext(
                1L, 81L, 505L, 9L, MemberType.INTERNAL, 1L, Instant.now().plusSeconds(3600)
            ));
    }

    @Test
    void blocksPublicRouteStoreUploadPartWhenTemporaryIfcGuardRejects() {
        doThrow(new BusinessException(
            "TEMP_IFC_INTRANET_REQUIRED",
            "临时项目 IFC 模型请使用内网快速通道上传，暂不支持外网直接上传。",
            HttpStatus.FORBIDDEN
        )).when(guard).requireAllowedOnPublicRoute(505L, "us_1", 1);

        assertThatThrownBy(() -> service.storeUploadPart(
            505L, "tok", "us_1", 1, 1, "abc", "application/octet-stream", 4L,
            new ByteArrayInputStream(new byte[] {1, 2, 3, 4})
        ))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getCode())
            .isEqualTo("TEMP_IFC_INTRANET_REQUIRED");

        verifyNoInteractions(gateway);
    }

    @Test
    void forwardsUploadPartWhenGuardAllows() {
        var expected = new UnifiedFileCommandDtos.UploadPart(1, 4L, false, "abc");
        when(gateway.storeUploadPart(
            anyLong(), anyLong(), anyString(), anyInt(), anyInt(), anyString(), anyString(), anyLong(), any()
        )).thenReturn(expected);

        var actual = service.storeUploadPart(
            505L, "tok", "us_1", 1, 2, "abc", "application/pdf", 4L,
            new ByteArrayInputStream(new byte[] {1, 2, 3, 4})
        );

        assertThat(actual).isSameAs(expected);
        verify(guard).requireAllowedOnPublicRoute(505L, "us_1", 1);
    }
}
