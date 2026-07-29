package com.zhuoyu.delivery.collaboration.assetaccess.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.assetaccess.application.AssetAccessService;
import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

class AssetContentControllerTest {

    @Test
    void assetRouteIsNotConditionallyHiddenByComponentScanOrder() {
        assertThat(AssetAccessService.class.getAnnotation(ConditionalOnBean.class)).isNull();
        assertThat(AssetContentController.class.getAnnotation(ConditionalOnBean.class)).isNull();
    }

    @Test
    void explicitlyEnabledCurrentPreviewTicketUsesWorkspaceHeaderAndFrozenResponseContract() {
        AssetAccessService service = mock(AssetAccessService.class);
        AssetContentController controller = new AssetContentController(service, true);
        var issued = new AssetAccessService.IssuedTicket(
            "opaque", Instant.parse("2026-07-22T01:05:00Z")
        );
        when(service.issueCurrent(503L, 88L, AssetAccessSession.Action.PREVIEW, "workspace"))
            .thenReturn(issued);

        var response = controller.createCurrentPreviewTicket(503L, 88L, "workspace");

        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().data()).isEqualTo(issued);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        verify(service).issueCurrent(503L, 88L, AssetAccessSession.Action.PREVIEW, "workspace");
    }

    @Test
    void rangeRequestReauthorizesOnceThenStreamsOnlyRequestedBytesWithoutCaching() throws Exception {
        AssetAccessService service = mock(AssetAccessService.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setAssetShareEnabled(true);
        AssetContentController controller = new AssetContentController(service, properties);
        when(service.open("opaque")).thenReturn(new AssetAccessService.AuthorizedContent(
            new ByteArrayResource("abcdef".getBytes(StandardCharsets.UTF_8)),
            "application/octet-stream",
            6L,
            "model.ifc",
            "attachment"
        ));

        var response = controller.open("opaque", "bytes=2-4");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE)).isEqualTo("bytes 2-4/6");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeaders().getFirst("Cross-Origin-Resource-Policy")).isEqualTo("same-origin");
        assertThat(response.getHeaders().getFirst("Content-Security-Policy"))
            .contains("sandbox", "default-src 'none'");
        assertThat(response.getBody().getContentAsByteArray()).containsExactly(99, 100, 101);
        verify(service).open("opaque");
    }

    @Test
    void malformedRangeStillReauthorizesThenReturns416WithoutContent() throws Exception {
        AssetAccessService service = mock(AssetAccessService.class);
        CollaborationProperties properties = new CollaborationProperties();
        properties.setAssetShareEnabled(true);
        AssetContentController controller = new AssetContentController(service, properties);
        when(service.open("opaque")).thenReturn(new AssetAccessService.AuthorizedContent(
            new ByteArrayResource(new byte[] {1, 2, 3}),
            "application/octet-stream",
            3L,
            "file.bin",
            "inline"
        ));

        var response = controller.open("opaque", "bytes=9-10");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE)).isEqualTo("bytes */3");
        assertThat(response.getBody().contentLength()).isZero();
        verify(service).open("opaque");
    }

    @Test
    void gateARejectsOpeningAPreviouslyIssuedHandleBeforeStorageAccess() {
        AssetAccessService service = mock(AssetAccessService.class);
        AssetContentController controller = new AssetContentController(service);

        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> controller.open("opaque", null)
        )
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("FEATURE_DISABLED");

        verifyNoInteractions(service);
    }
}
