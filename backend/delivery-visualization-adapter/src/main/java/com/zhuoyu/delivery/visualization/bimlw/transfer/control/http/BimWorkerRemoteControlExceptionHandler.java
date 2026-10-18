package com.zhuoyu.delivery.visualization.bimlw.transfer.control.http;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.http.BimWorkerRemoteIdentityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Stable, storage-coordinate-free errors for the remote control adapter. */
@RestControllerAdvice(assignableTypes = BimWorkerRemoteControlController.class)
public final class BimWorkerRemoteControlExceptionHandler {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final Clock clock;

    public BimWorkerRemoteControlExceptionHandler() {
        this(Clock.systemUTC());
    }

    BimWorkerRemoteControlExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(BimWorkerRemoteControlException.class)
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope> handleControl(
        BimWorkerRemoteControlException exception
    ) {
        return response(exception.code(), exception.getMessage());
    }

    @ExceptionHandler(BimWorkerRemoteIdentityException.class)
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope> handleIdentity(
        BimWorkerRemoteIdentityException ignored
    ) {
        return response(
            BimWorkerErrorCode.NODE_IDENTITY_MISMATCH,
            "worker device identity is unavailable"
        );
    }

    @ExceptionHandler({
        IllegalArgumentException.class,
        HttpMessageNotReadableException.class
    })
    public ResponseEntity<BimWorkerErrorContracts.ErrorEnvelope> handleInvalid(
        Exception ignored
    ) {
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
        String traceId = TraceIdHolder.getTraceId();
        if (traceId == null || !traceId.matches("[0-9a-f]{32}")) {
            traceId = randomHex(16);
        }
        Long retry = disposition.retryable() ? 5L : null;
        BimWorkerErrorContracts.ErrorEnvelope envelope =
            new BimWorkerErrorContracts.ErrorEnvelope(
                new BimWorkerProtocolV1.Metadata(
                    BimWorkerProtocolV1.VERSION,
                    "bimrequest_" + randomHex(32),
                    now
                ),
                code.name(),
                safeMessage,
                disposition.retryable(),
                retry,
                traceId,
                disposition.action(),
                now
            );
        ResponseEntity.BodyBuilder response = ResponseEntity
            .status(disposition.status())
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header(TraceIdHolder.TRACE_ID_HEADER, traceId);
        if (retry != null) {
            response.header(HttpHeaders.RETRY_AFTER, retry.toString());
        }
        return response.body(envelope);
    }

    private static Disposition disposition(BimWorkerErrorCode code) {
        return switch (code) {
            case NODE_NOT_REGISTERED, NODE_IDENTITY_MISMATCH,
                NODE_CERTIFICATE_EXPIRED, NODE_CERTIFICATE_REVOKED ->
                new Disposition(
                    HttpStatus.FORBIDDEN,
                    false,
                    BimWorkerErrorContracts.RequiredAction.RE_REGISTER
                );
            case AGENT_UPGRADE_REQUIRED -> new Disposition(
                HttpStatus.UPGRADE_REQUIRED,
                false,
                BimWorkerErrorContracts.RequiredAction.UPGRADE_AGENT
            );
            case NODE_RESOURCE_LIMIT -> new Disposition(
                HttpStatus.TOO_MANY_REQUESTS,
                true,
                BimWorkerErrorContracts.RequiredAction.NONE
            );
            case NODE_DRAINING, NODE_CAPABILITY_MISMATCH -> new Disposition(
                HttpStatus.CONFLICT,
                false,
                BimWorkerErrorContracts.RequiredAction.DRAIN_NODE
            );
            case ATTEMPT_CREDENTIAL_INVALID -> new Disposition(
                HttpStatus.FORBIDDEN,
                false,
                BimWorkerErrorContracts.RequiredAction.RECLAIM_ATTEMPT
            );
            case ATTEMPT_NOT_AVAILABLE, ATTEMPT_NOT_RUNNING,
                ATTEMPT_BINDING_MISMATCH, ATTEMPT_CANCELED,
                LEASE_EXPIRED, LEASE_EPOCH_MISMATCH,
                FENCING_TOKEN_MISMATCH, SOURCE_BINDING_CHANGED ->
                new Disposition(
                    HttpStatus.CONFLICT,
                    false,
                    BimWorkerErrorContracts.RequiredAction.STOP_ATTEMPT
                );
            default -> new Disposition(
                HttpStatus.BAD_REQUEST,
                false,
                BimWorkerErrorContracts.RequiredAction.NONE
            );
        };
    }

    private static String randomHex(int bytes) {
        byte[] entropy = new byte[bytes];
        RANDOM.nextBytes(entropy);
        return HexFormat.of().formatHex(entropy);
    }

    private record Disposition(
        HttpStatus status,
        boolean retryable,
        BimWorkerErrorContracts.RequiredAction action
    ) { }
}
