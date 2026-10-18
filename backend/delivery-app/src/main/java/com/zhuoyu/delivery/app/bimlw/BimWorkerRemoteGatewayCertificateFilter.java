package com.zhuoyu.delivery.app.bimlw;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerRemoteGatewayRoutes;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteNodePrincipal;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerNodeCertificateRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Converts a servlet-container verified client certificate into one active BIM
 * worker identity. No employee token or caller-supplied node header is read.
 */
public final class BimWorkerRemoteGatewayCertificateFilter
    extends OncePerRequestFilter {

    public static final String CERTIFICATE_ATTRIBUTE =
        "jakarta.servlet.request.X509Certificate";
    private static final String WORKER_AUTHORITY = "ROLE_BIM_WORKER_REMOTE";

    private final BimWorkerNodeCertificateRepository certificates;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Supplier<String> requestDigest;
    private final Supplier<String> traceIdentifier;

    public BimWorkerRemoteGatewayCertificateFilter(
        BimWorkerNodeCertificateRepository certificates,
        ObjectMapper objectMapper
    ) {
        this(
            certificates,
            objectMapper,
            Clock.systemUTC(),
            () -> randomHex(32),
            () -> randomHex(16)
        );
    }

    BimWorkerRemoteGatewayCertificateFilter(
        BimWorkerNodeCertificateRepository certificates,
        ObjectMapper objectMapper,
        Clock clock,
        Supplier<String> requestDigest,
        Supplier<String> traceIdentifier
    ) {
        this.certificates = Objects.requireNonNull(
            certificates,
            "certificates"
        );
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.requestDigest = Objects.requireNonNull(
            requestDigest,
            "requestDigest"
        );
        this.traceIdentifier = Objects.requireNonNull(
            traceIdentifier,
            "traceIdentifier"
        );
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.equals(BimWorkerRemoteGatewayRoutes.BASE)
            && !path.startsWith(BimWorkerRemoteGatewayRoutes.BASE + "/");
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        // Source Range responses use Servlet async streaming. Each async
        // dispatch must reconstruct the worker principal from the verified
        // client certificate because this gateway is deliberately stateless.
        return false;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        X509Certificate certificate = leafCertificate(request);
        if (certificate == null) {
            reject(
                response,
                HttpStatus.UNAUTHORIZED,
                BimWorkerErrorCode.NODE_IDENTITY_MISMATCH,
                "worker device certificate is required",
                BimWorkerErrorContracts.RequiredAction.RE_REGISTER
            );
            return;
        }
        Instant now = clock.instant();
        try {
            certificate.checkValidity(Date.from(now));
        } catch (CertificateExpiredException | CertificateNotYetValidException
            invalid) {
            reject(
                response,
                HttpStatus.FORBIDDEN,
                BimWorkerErrorCode.NODE_CERTIFICATE_EXPIRED,
                "worker device certificate is not currently valid",
                BimWorkerErrorContracts.RequiredAction.RENEW_CERTIFICATE
            );
            return;
        }
        String fingerprint;
        try {
            fingerprint = sha256(certificate.getEncoded());
        } catch (CertificateEncodingException invalid) {
            reject(
                response,
                HttpStatus.FORBIDDEN,
                BimWorkerErrorCode.NODE_IDENTITY_MISMATCH,
                "worker device certificate is invalid",
                BimWorkerErrorContracts.RequiredAction.RE_REGISTER
            );
            return;
        }
        Optional<BimWorkerNodeCertificateRepository.ActiveNodeCertificate>
            resolved = certificates.resolveActiveNodeByFingerprint(
                fingerprint,
                now
            );
        if (resolved.isEmpty()) {
            reject(
                response,
                HttpStatus.FORBIDDEN,
                BimWorkerErrorCode.NODE_CERTIFICATE_REVOKED,
                "worker device certificate is not active",
                BimWorkerErrorContracts.RequiredAction.RENEW_CERTIFICATE
            );
            return;
        }
        var active = resolved.orElseThrow();
        var principal = new BimWorkerRemoteNodePrincipal(
            active.nodeHandle(),
            "certfp_" + fingerprint
        );
        var authentication = new PreAuthenticatedAuthenticationToken(
            principal,
            null,
            List.of(new SimpleGrantedAuthority(WORKER_AUTHORITY))
        );
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        try {
            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    void rejectMissingAuthentication(HttpServletResponse response)
        throws IOException {
        reject(
            response,
            HttpStatus.UNAUTHORIZED,
            BimWorkerErrorCode.NODE_IDENTITY_MISMATCH,
            "worker device identity is unavailable",
            BimWorkerErrorContracts.RequiredAction.RE_REGISTER
        );
    }

    private void reject(
        HttpServletResponse response,
        HttpStatus status,
        BimWorkerErrorCode code,
        String message,
        BimWorkerErrorContracts.RequiredAction requiredAction
    ) throws IOException {
        if (response.isCommitted()) return;
        Instant now = clock.instant();
        String traceId = safeTraceId();
        var body = new BimWorkerErrorContracts.ErrorEnvelope(
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                "bimrequest_" + requireHex(requestDigest.get(), 64),
                now
            ),
            code.name(),
            message,
            false,
            null,
            traceId,
            requiredAction,
            now
        );
        response.resetBuffer();
        response.setStatus(status.value());
        response.setCharacterEncoding(java.nio.charset.StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(TraceIdHolder.TRACE_ID_HEADER, traceId);
        objectMapper.writeValue(response.getOutputStream(), body);
        response.flushBuffer();
    }

    private String safeTraceId() {
        String current = TraceIdHolder.getTraceId();
        if (current != null && current.matches("[0-9a-f]{32}")) {
            return current;
        }
        return requireHex(traceIdentifier.get(), 32);
    }

    private static X509Certificate leafCertificate(
        HttpServletRequest request
    ) {
        Object attribute = request.getAttribute(CERTIFICATE_ATTRIBUTE);
        if (!(attribute instanceof X509Certificate[] chain)
            || chain.length == 0) {
            return null;
        }
        return chain[0];
    }

    static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String randomHex(int byteCount) {
        byte[] value = new byte[byteCount];
        new java.security.SecureRandom().nextBytes(value);
        return HexFormat.of().formatHex(value);
    }

    private static String requireHex(String value, int length) {
        String safe = Objects.requireNonNull(value, "random value");
        if (!safe.matches("[0-9a-f]{" + length + "}")) {
            throw new IllegalStateException("random value has invalid format");
        }
        return safe;
    }
}
