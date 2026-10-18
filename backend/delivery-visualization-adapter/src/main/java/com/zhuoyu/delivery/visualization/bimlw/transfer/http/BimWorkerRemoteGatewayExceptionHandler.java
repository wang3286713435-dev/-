package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactUploadException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerTransferException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** Stable, non-disclosing machine errors for the certificate-only gateway. */
@RestControllerAdvice(assignableTypes = BimWorkerRemoteGatewayController.class)
public final class BimWorkerRemoteGatewayExceptionHandler {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long RETRY_AFTER_SECONDS = 5L;

    private final Clock clock;
    private final Supplier<String> requestDigest;
    private final Supplier<String> traceIdentifier;

    public BimWorkerRemoteGatewayExceptionHandler() {
        this(
            Clock.systemUTC(),
            () -> randomHex(32),
            () -> randomHex(16)
        );
    }

    BimWorkerRemoteGatewayExceptionHandler(
        Clock clock,
        Supplier<String> requestDigest,
        Supplier<String> traceIdentifier
    ) {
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

    @ExceptionHandler(BimWorkerTransferException.class)
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope> handleTransfer(
        BimWorkerTransferException exception
    ) {
        return response(exception.code(), exception.getMessage());
    }

    @ExceptionHandler(BimWorkerArtifactUploadException.class)
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope> handleUpload(
        BimWorkerArtifactUploadException exception
    ) {
        return response(exception.code(), exception.getMessage());
    }

    @ExceptionHandler(BimWorkerPublicationCleanupException.class)
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope>
        handlePublicationCleanup(
            BimWorkerPublicationCleanupException exception
        ) {
        return response(exception.code(), exception.getMessage());
    }

    @ExceptionHandler(BimWorkerRemoteIdentityException.class)
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope> handleIdentity(
        BimWorkerRemoteIdentityException exception
    ) {
        return response(
            BimWorkerErrorCode.NODE_IDENTITY_MISMATCH,
            "worker device identity is unavailable"
        );
    }

    @ExceptionHandler({
        IllegalArgumentException.class,
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class,
        MissingServletRequestPartException.class,
        MultipartException.class
    })
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope>
        handleInvalidMessage(Exception ignored) {
        return response(
            BimWorkerErrorCode.PROTOCOL_MESSAGE_INVALID,
            "worker protocol message is invalid"
        );
    }

    private ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope> response(
        BimWorkerErrorCode code,
        String safeMessage
    ) {
        Instant now = clock.instant();
        Disposition disposition = disposition(code);
        String traceId = currentTraceId();
        BimWorkerErrorContracts.ErrorEnvelope body =
            new BimWorkerErrorContracts.ErrorEnvelope(
                new BimWorkerProtocolV1.Metadata(
                    BimWorkerProtocolV1.VERSION,
                    "bimrequest_" + requireHex(requestDigest.get(), 64),
                    now
                ),
                code.name(),
                safeMessage,
                disposition.retryable(),
                disposition.retryable() ? RETRY_AFTER_SECONDS : null,
                traceId,
                disposition.requiredAction(),
                now
            );
        ResponseEntity.BodyBuilder builder = ResponseEntity
            .status(disposition.status())
            .header(TraceIdHolder.TRACE_ID_HEADER, traceId)
            .header(HttpHeaders.CACHE_CONTROL, "no-store");
        if (disposition.retryable()) {
            builder.header(
                HttpHeaders.RETRY_AFTER,
                Long.toString(RETRY_AFTER_SECONDS)
            );
        }
        return builder.body(body);
    }

    private String currentTraceId() {
        String existing = TraceIdHolder.getTraceId();
        if (existing != null && existing.matches("[0-9a-f]{32}")) {
            return existing;
        }
        return requireHex(traceIdentifier.get(), 32);
    }

    private static Disposition disposition(BimWorkerErrorCode code) {
        return switch (code) {
            case PROTOCOL_VERSION_UNSUPPORTED -> disposition(
                HttpStatus.BAD_REQUEST,
                false,
                BimWorkerErrorContracts.RequiredAction.UPGRADE_AGENT
            );
            case PROTOCOL_MESSAGE_INVALID, TRANSFER_RANGE_TOO_LARGE ->
                disposition(
                    HttpStatus.BAD_REQUEST,
                    false,
                    BimWorkerErrorContracts.RequiredAction.NONE
                );
            case UPLOAD_PART_TOO_LARGE -> disposition(
                HttpStatus.PAYLOAD_TOO_LARGE,
                false,
                BimWorkerErrorContracts.RequiredAction.RESTART_TRANSFER
            );
            case TRANSFER_RANGE_NOT_SATISFIABLE -> disposition(
                HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE,
                false,
                BimWorkerErrorContracts.RequiredAction.RESTART_TRANSFER
            );
            case TRANSFER_BACKPRESSURE, UPLOAD_BACKPRESSURE,
                NODE_RESOURCE_LIMIT -> disposition(
                    HttpStatus.TOO_MANY_REQUESTS,
                    true,
                    BimWorkerErrorContracts.RequiredAction.NONE
                );
            case NODE_NOT_REGISTERED -> disposition(
                HttpStatus.FORBIDDEN,
                false,
                BimWorkerErrorContracts.RequiredAction.RE_REGISTER
            );
            case NODE_IDENTITY_MISMATCH, NODE_CERTIFICATE_EXPIRED,
                NODE_CERTIFICATE_REVOKED -> disposition(
                    HttpStatus.FORBIDDEN,
                    false,
                    BimWorkerErrorContracts.RequiredAction.RE_REGISTER
                );
            case AGENT_UPGRADE_REQUIRED -> disposition(
                HttpStatus.UPGRADE_REQUIRED,
                false,
                BimWorkerErrorContracts.RequiredAction.UPGRADE_AGENT
            );
            case NODE_DRAINING, NODE_CAPABILITY_MISMATCH -> disposition(
                HttpStatus.CONFLICT,
                false,
                BimWorkerErrorContracts.RequiredAction.DRAIN_NODE
            );
            case PUBLICATION_NOT_READY, PUBLICATION_OUTCOME_UNKNOWN ->
                disposition(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    true,
                    BimWorkerErrorContracts.RequiredAction.RESTART_TRANSFER
                );
            case EXPORT_TICKET_INVALID, EXPORT_TICKET_EXPIRED,
                EXPORT_TICKET_REPLAYED, TRANSFER_SESSION_INVALID,
                TRANSFER_SESSION_EXPIRED,
                TRANSFER_SESSION_INSTANCE_MISMATCH,
                TRANSFER_RANGE_OUT_OF_ORDER, UPLOAD_SESSION_INVALID,
                UPLOAD_SESSION_EXPIRED, UPLOAD_SESSION_REPLAYED,
                UPLOAD_PART_OUT_OF_ORDER, UPLOAD_PART_MISMATCH,
                UPLOAD_INCOMPLETE, ARTIFACT_SET_INVALID,
                ARTIFACT_SET_DIGEST_MISMATCH -> disposition(
                    HttpStatus.CONFLICT,
                    false,
                    BimWorkerErrorContracts.RequiredAction.RESTART_TRANSFER
                );
            case ATTEMPT_CREDENTIAL_INVALID -> disposition(
                HttpStatus.FORBIDDEN,
                false,
                BimWorkerErrorContracts.RequiredAction.RECLAIM_ATTEMPT
            );
            case ATTEMPT_NOT_AVAILABLE, ATTEMPT_NOT_RUNNING,
                ATTEMPT_BINDING_MISMATCH, ATTEMPT_CANCELED,
                LEASE_EXPIRED, LEASE_EPOCH_MISMATCH,
                FENCING_TOKEN_MISMATCH, SOURCE_BINDING_CHANGED,
                PUBLICATION_REJECTED, CLEANUP_AUTHORIZATION_INVALID,
                CLEANUP_AUTHORIZATION_EXPIRED,
                CLEANUP_AUTHORIZATION_MISMATCH -> disposition(
                    HttpStatus.CONFLICT,
                    false,
                    BimWorkerErrorContracts.RequiredAction.STOP_ATTEMPT
                );
            case REQUEST_REPLAYED, CLEANUP_ACK_REPLAYED,
                CLOCK_SKEW_TOO_LARGE -> disposition(
                    HttpStatus.CONFLICT,
                    false,
                    BimWorkerErrorContracts.RequiredAction.NONE
                );
        };
    }

    private static Disposition disposition(
        HttpStatus status,
        boolean retryable,
        BimWorkerErrorContracts.RequiredAction requiredAction
    ) {
        return new Disposition(status, retryable, requiredAction);
    }

    private static String randomHex(int byteCount) {
        byte[] value = new byte[byteCount];
        RANDOM.nextBytes(value);
        return HexFormat.of().formatHex(value);
    }

    private static String requireHex(String value, int length) {
        String safe = Objects.requireNonNull(value, "random value");
        if (!safe.matches("[0-9a-f]{" + length + "}")) {
            throw new IllegalStateException("random value has invalid format");
        }
        return safe;
    }

    private record Disposition(
        HttpStatus status,
        boolean retryable,
        BimWorkerErrorContracts.RequiredAction requiredAction
    ) {
    }
}
