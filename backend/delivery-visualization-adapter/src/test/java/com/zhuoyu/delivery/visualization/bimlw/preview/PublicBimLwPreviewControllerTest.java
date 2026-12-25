package com.zhuoyu.delivery.visualization.bimlw.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import java.net.URI;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

class PublicBimLwPreviewControllerTest {

    private final BimLwPreviewShareService service = mock(BimLwPreviewShareService.class);
    private PublicBimLwPreviewController controller;

    @BeforeEach
    void setUp() {
        controller = new PublicBimLwPreviewController(service);
    }

    @Test
    void contentRedirectsWithTemporaryRedirectAndSecurityHeadersWhenCosPresignedUrlExists() {
        URI cosUri = URI.create("https://bucket-123.cos.ap-guangzhou.myqcloud.com/collab/v1/temp-bim/obj?q-sign-time=1;2");
        when(service.resolveCosRedirect("sess-1", "res_1")).thenReturn(Optional.of(cosUri));

        var response = controller.content("sess-1", "res_1", null, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TEMPORARY_REDIRECT);
        assertThat(response.getHeaders().getLocation()).isEqualTo(cosUri);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(response.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
        verify(service, never()).openResource("sess-1", "res_1", null, true);
    }

    @Test
    void contentWithLocalDeliveryBypassesCosRedirectAndStreamsFromMinio() {
        byte[] bytes = new byte[] {1, 2, 3, 4};
        var artifact = new BimLwV2ViewerAccessService.AuthorizedArtifact(
            new StorageService.StoredRangeResource(
                new ByteArrayResource(bytes), "application/octet-stream", bytes.length, 0L, bytes.length
            ),
            false
        );
        when(service.openResource("sess-1", "res_1", null, false)).thenReturn(artifact);

        var response = controller.content("sess-1", "res_1", null, "local");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(service, never()).resolveCosRedirect("sess-1", "res_1");
        verify(service).openResource("sess-1", "res_1", null, false);
    }

    @Test
    void contentPrefersPerTabPreviewSessionHeaderOverOverwrittenCookie() {
        URI cosUri = URI.create("https://bucket-123.cos.ap-guangzhou.myqcloud.com/collab/v1/temp-bim/tab1");
        when(service.resolveCosRedirect("tab-1-session", "res_tab1")).thenReturn(Optional.of(cosUri));

        var response = controller.content("tab-2-cookie-overwritten", "tab-1-session", "res_tab1", null, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TEMPORARY_REDIRECT);
        assertThat(response.getHeaders().getLocation()).isEqualTo(cosUri);
        verify(service).resolveCosRedirect("tab-1-session", "res_tab1");
    }
}
