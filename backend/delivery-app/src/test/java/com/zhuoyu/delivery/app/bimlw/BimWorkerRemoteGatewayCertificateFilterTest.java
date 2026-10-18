package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteNodePrincipal;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerNodeCertificateRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.DispatcherType;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class BimWorkerRemoteGatewayCertificateFilterTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");
    private static final String NODE = "bimnode_" + "b".repeat(64);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesOnlyTheCertificateResolvedActiveNode() throws Exception {
        byte[] encodedCertificate = "worker-certificate".getBytes();
        X509Certificate certificate = mock(X509Certificate.class);
        when(certificate.getEncoded()).thenReturn(encodedCertificate);
        BimWorkerNodeCertificateRepository certificates = mock(
            BimWorkerNodeCertificateRepository.class
        );
        when(certificates.resolveActiveNodeByFingerprint(any(), eq(NOW)))
            .thenReturn(Optional.of(
                new BimWorkerNodeCertificateRepository.ActiveNodeCertificate(
                    7L,
                    9L,
                    NODE,
                    2
                )
            ));
        BimWorkerRemoteGatewayCertificateFilter filter = filter(certificates);
        MockHttpServletRequest request = internalRequest();
        request.setAttribute(
            BimWorkerRemoteGatewayCertificateFilter.CERTIFICATE_ATTRIBUTE,
            new X509Certificate[] {certificate}
        );
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        AtomicReference<Object> principalSeenByApplication =
            new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            principalSeenByApplication.set(
                SecurityContextHolder.getContext()
                    .getAuthentication()
                    .getPrincipal()
            );
            return null;
        }).when(chain).doFilter(request, response);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        assertThat(SecurityContextHolder.getContext().getAuthentication())
            .isNull();
        verify(certificates).resolveActiveNodeByFingerprint(
            BimWorkerRemoteGatewayCertificateFilter.sha256(encodedCertificate),
            NOW
        );
        assertThat(principalSeenByApplication.get())
            .isInstanceOf(BimWorkerRemoteNodePrincipal.class);
    }

    @Test
    void rejectsMissingCertificatesWithoutConsultingEmployeeAuthentication()
        throws Exception {
        BimWorkerNodeCertificateRepository certificates = mock(
            BimWorkerNodeCertificateRepository.class
        );
        BimWorkerRemoteGatewayCertificateFilter filter = filter(certificates);
        MockHttpServletRequest request = internalRequest();
        request.addHeader("Authorization", "Bearer employee-token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        verify(certificates, never()).resolveActiveNodeByFingerprint(any(), any());
        assertThat(response.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(response.getContentAsString())
            .contains("NODE_IDENTITY_MISMATCH")
            .doesNotContain("employee-token");
    }

    @Test
    void rejectsARevokedOrUnknownCertificateAndDoesNotTrustNodeHeaders()
        throws Exception {
        X509Certificate certificate = mock(X509Certificate.class);
        when(certificate.getEncoded()).thenReturn("unknown-cert".getBytes());
        BimWorkerNodeCertificateRepository certificates = mock(
            BimWorkerNodeCertificateRepository.class
        );
        when(certificates.resolveActiveNodeByFingerprint(any(), eq(NOW)))
            .thenReturn(Optional.empty());
        BimWorkerRemoteGatewayCertificateFilter filter = filter(certificates);
        MockHttpServletRequest request = internalRequest();
        request.addHeader("X-Bim-Node-Id", NODE);
        request.setAttribute(
            BimWorkerRemoteGatewayCertificateFilter.CERTIFICATE_ATTRIBUTE,
            new X509Certificate[] {certificate}
        );
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(response.getContentAsString())
            .contains("NODE_CERTIFICATE_REVOKED")
            .doesNotContain(NODE);
    }

    @Test
    void ignoresNonGatewayRequests() throws Exception {
        BimWorkerNodeCertificateRepository certificates = mock(
            BimWorkerNodeCertificateRepository.class
        );
        BimWorkerRemoteGatewayCertificateFilter filter = filter(certificates);
        MockHttpServletRequest request = new MockHttpServletRequest(
            "GET",
            "/actuator/health"
        );
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        verify(certificates, never()).resolveActiveNodeByFingerprint(any(), any());
    }

    @Test
    void reauthenticatesTheWorkerCertificateOnAsyncRangeDispatch()
        throws Exception {
        byte[] encodedCertificate = "worker-certificate".getBytes();
        X509Certificate certificate = mock(X509Certificate.class);
        when(certificate.getEncoded()).thenReturn(encodedCertificate);
        BimWorkerNodeCertificateRepository certificates = mock(
            BimWorkerNodeCertificateRepository.class
        );
        when(certificates.resolveActiveNodeByFingerprint(any(), eq(NOW)))
            .thenReturn(Optional.of(
                new BimWorkerNodeCertificateRepository.ActiveNodeCertificate(
                    7L,
                    9L,
                    NODE,
                    2
                )
            ));
        BimWorkerRemoteGatewayCertificateFilter filter = filter(certificates);
        MockHttpServletRequest request = internalRequest();
        request.setDispatcherType(DispatcherType.ASYNC);
        request.setAttribute(
            BimWorkerRemoteGatewayCertificateFilter.CERTIFICATE_ATTRIBUTE,
            new X509Certificate[] {certificate}
        );
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        verify(certificates).resolveActiveNodeByFingerprint(
            BimWorkerRemoteGatewayCertificateFilter.sha256(encodedCertificate),
            NOW
        );
    }

    private static BimWorkerRemoteGatewayCertificateFilter filter(
        BimWorkerNodeCertificateRepository certificates
    ) {
        ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule());
        return new BimWorkerRemoteGatewayCertificateFilter(
            certificates,
            objectMapper,
            Clock.fixed(NOW, ZoneOffset.UTC),
            () -> "a".repeat(64),
            () -> "c".repeat(32)
        );
    }

    private static MockHttpServletRequest internalRequest() {
        return new MockHttpServletRequest(
            "POST",
            "/api/internal/bim-worker/v1/source/export-tickets"
        );
    }
}
