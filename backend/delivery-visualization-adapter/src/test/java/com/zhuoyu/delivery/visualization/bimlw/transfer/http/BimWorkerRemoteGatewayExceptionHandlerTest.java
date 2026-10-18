package com.zhuoyu.delivery.visualization.bimlw.transfer.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactUploadException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerTransferException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class BimWorkerRemoteGatewayExceptionHandlerTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");

    @Test
    void mapsBackpressureToARetryableMachineError() {
        var handler = handler();

        var response = handler.handleTransfer(new BimWorkerTransferException(
            BimWorkerErrorCode.TRANSFER_BACKPRESSURE,
            "source transfer session capacity is busy"
        ));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getBody()).satisfies(body -> {
            assertThat(body.rawCode()).isEqualTo("TRANSFER_BACKPRESSURE");
            assertThat(body.retryable()).isTrue();
            assertThat(body.retryAfterSeconds()).isEqualTo(5L);
            assertThat(body.requiredAction())
                .isEqualTo(BimWorkerErrorContracts.RequiredAction.NONE);
            assertThat(body.traceId()).matches("[0-9a-f]{32}");
            assertThat(body.serverTime()).isEqualTo(NOW);
        });
    }

    @Test
    void mapsUnknownPublicationOutcomeToReconciliationInsteadOfSuccess() {
        var response = handler().handleUpload(
            new BimWorkerArtifactUploadException(
                BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
                "artifact candidate handoff outcome is unknown"
            )
        );

        assertThat(response.getStatusCode()).isEqualTo(
            HttpStatus.SERVICE_UNAVAILABLE
        );
        assertThat(response.getBody()).satisfies(body -> {
            assertThat(body.retryable()).isTrue();
            assertThat(body.requiredAction()).isEqualTo(
                BimWorkerErrorContracts.RequiredAction.RESTART_TRANSFER
            );
        });
    }

    @Test
    void mapsOrdinaryRequestFailuresWithoutEchoingTheRejectedInput() {
        var response = handler().handleInvalidMessage(
            new IllegalArgumentException(
                "s3://secret-bucket/private/model.ifc"
            )
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).satisfies(body -> {
            assertThat(body.rawCode()).isEqualTo("PROTOCOL_MESSAGE_INVALID");
            assertThat(body.message()).isEqualTo("worker protocol message is invalid");
            assertThat(body.toString()).doesNotContain(
                "secret-bucket",
                "model.ifc"
            );
        });
    }

    @Test
    void rejectsAnUntrustedPrincipalAsADeviceIdentityFailure() {
        var response = handler().handleIdentity(
            new BimWorkerRemoteIdentityException(
                "worker device identity is unavailable"
            )
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).satisfies(body -> {
            assertThat(body.rawCode()).isEqualTo("NODE_IDENTITY_MISMATCH");
            assertThat(body.requiredAction()).isEqualTo(
                BimWorkerErrorContracts.RequiredAction.RE_REGISTER
            );
        });
    }

    @Test
    void mapsCleanupCredentialMismatchToANonRetryableAttemptStop() {
        var response = handler().handlePublicationCleanup(
            new BimWorkerPublicationCleanupException(
                BimWorkerErrorCode.CLEANUP_AUTHORIZATION_MISMATCH,
                "cleanup authorization does not match"
            )
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).satisfies(body -> {
            assertThat(body.rawCode()).isEqualTo(
                "CLEANUP_AUTHORIZATION_MISMATCH"
            );
            assertThat(body.retryable()).isFalse();
            assertThat(body.requiredAction()).isEqualTo(
                BimWorkerErrorContracts.RequiredAction.STOP_ATTEMPT
            );
        });
    }

    private static BimWorkerRemoteGatewayExceptionHandler handler() {
        return new BimWorkerRemoteGatewayExceptionHandler(
            Clock.fixed(NOW, ZoneOffset.UTC),
            () -> "a".repeat(64),
            () -> "b".repeat(32)
        );
    }
}
