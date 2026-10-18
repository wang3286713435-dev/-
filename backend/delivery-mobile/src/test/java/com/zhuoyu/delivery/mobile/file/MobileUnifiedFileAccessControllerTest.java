package com.zhuoyu.delivery.mobile.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

class MobileUnifiedFileAccessControllerTest {

    @Test
    void contentEndpointServesAValidatedSingleByteRange() throws Exception {
        MobileUnifiedFileAccessService service = mock(MobileUnifiedFileAccessService.class);
        MobilePrincipalAccessor principals = mock(MobilePrincipalAccessor.class);
        var current = mock(MobilePrincipalAccessor.CurrentMobileSession.class);
        var controller = new MobileUnifiedFileAccessController(service, principals);
        when(principals.requireCurrent()).thenReturn(current);
        when(service.open(current, "opaque-ticket")).thenReturn(
            new MobileUnifiedFileAccessService.AuthorizedContent(
                new ByteArrayResource("abcdef".getBytes(StandardCharsets.UTF_8)),
                "application/pdf",
                6L,
                "资料.pdf",
                "inline"
            )
        );

        var response = controller.open("opaque-ticket", "bytes=1-3");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE))
            .isEqualTo("bytes 1-3/6");
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCEPT_RANGES))
            .isEqualTo("bytes");
        assertThat(response.getHeaders().getFirst("X-Accel-Buffering")).isEqualTo("no");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getInputStream().readAllBytes())
            .isEqualTo("bcd".getBytes(StandardCharsets.UTF_8));
    }
}
