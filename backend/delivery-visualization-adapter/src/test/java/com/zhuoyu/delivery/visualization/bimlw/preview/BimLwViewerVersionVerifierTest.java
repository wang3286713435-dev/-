package com.zhuoyu.delivery.visualization.bimlw.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwViewerVersionVerifier.ProbeResponse;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwViewerVersionVerifier.VerificationResult;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BimLwViewerVersionVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private TemporaryModelPublicationProperties properties;

    @BeforeEach
    void setUp() {
        properties = new TemporaryModelPublicationProperties();
        properties.setExpectedViewerBuildId("viewer-0.4.0-d54dde42b949209d");
        properties.setViewerBaseUrl("https://viewer.zhuoyusmart.top");
        properties.setViewerCheckPath("/employee-viewer/viewer-0.4.0-d54dde42b949209d/bim-viewer.html");
    }

    @Test
    void verifiesMatchingHeaderBuildId() {
        var verifier = new BimLwViewerVersionVerifier(
            properties,
            (uri, timeout) -> new ProbeResponse(200, "viewer-0.4.0-d54dde42b949209d", "<html></html>"),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        VerificationResult result = verifier.verify();

        assertThat(result.verified()).isTrue();
        assertThat(result.observedBuildId()).isEqualTo("viewer-0.4.0-d54dde42b949209d");
        assertThat(result.verifiedAt()).isEqualTo(NOW);
    }

    @Test
    void verifiesExpectedBuildIdInsideHtmlBodyWhenHeaderOmitted() {
        var verifier = new BimLwViewerVersionVerifier(
            properties,
            (uri, timeout) -> new ProbeResponse(200, null, "<script>window.__BUILD__='viewer-0.4.0-d54dde42b949209d'</script>"),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        VerificationResult result = verifier.verify();

        assertThat(result.verified()).isTrue();
    }

    @Test
    void failsWhenHeaderBuildIdMismatches() {
        var verifier = new BimLwViewerVersionVerifier(
            properties,
            (uri, timeout) -> new ProbeResponse(200, "viewer-0.3.9-stale", ""),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        VerificationResult result = verifier.verify();

        assertThat(result.verified()).isFalse();
        assertThat(result.failureCode()).isEqualTo("VIEWER_VERSION_MISMATCH");
        assertThat(result.observedBuildId()).isEqualTo("viewer-0.3.9-stale");
    }

    @Test
    void failsWhenHttpStatusIsNot200() {
        var verifier = new BimLwViewerVersionVerifier(
            properties,
            (uri, timeout) -> new ProbeResponse(503, null, "unavailable"),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        VerificationResult result = verifier.verify();

        assertThat(result.verified()).isFalse();
        assertThat(result.failureCode()).isEqualTo("VIEWER_UNREACHABLE");
    }

    @Test
    void rejectsNonHttpsRemoteViewerUrl() {
        properties.setViewerCheckUrl("http://viewer.zhuoyusmart.top/check");
        var verifier = new BimLwViewerVersionVerifier(
            properties,
            (uri, timeout) -> new ProbeResponse(200, "viewer-0.4.0-d54dde42b949209d", ""),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        VerificationResult result = verifier.verify();

        assertThat(result.verified()).isFalse();
        assertThat(result.failureCode()).isEqualTo("VIEWER_CHECK_URL_INVALID");
    }

    @Test
    void allowsPrivateLanHttpViewerUrl() {
        properties.setViewerCheckUrl("http://192.168.1.22:15174/public-bim-viewer.html");
        var verifier = new BimLwViewerVersionVerifier(
            properties,
            (uri, timeout) -> new ProbeResponse(200, null, "<html data-viewer-build=\"viewer-0.4.0-d54dde42b949209d\"></html>"),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        VerificationResult result = verifier.verify();

        assertThat(result.verified()).isTrue();
    }

    @Test
    void handlesNetworkIoFailureCleanly() {
        var verifier = new BimLwViewerVersionVerifier(
            properties,
            (uri, timeout) -> {
                throw new IOException("timeout");
            },
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        VerificationResult result = verifier.verify();

        assertThat(result.verified()).isFalse();
        assertThat(result.failureCode()).isEqualTo("VIEWER_VERIFICATION_FAILED");
    }
}
