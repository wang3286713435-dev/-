package com.zhuoyu.delivery.visualization.bimlw.transfer.control.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class BimWorkerRemoteControlExceptionHandlerTest {

    @Test
    void returnsAStableErrorWithoutLeakingTheOriginalStorageContext() {
        BimWorkerRemoteControlExceptionHandler handler =
            new BimWorkerRemoteControlExceptionHandler(Clock.fixed(
                Instant.parse("2026-08-08T00:00:00Z"),
                ZoneOffset.UTC
            ));

        var response = handler.handleControl(
            new BimWorkerRemoteControlException(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "worker attempt binding is no longer valid"
            )
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().rawCode())
            .isEqualTo("ATTEMPT_BINDING_MISMATCH");
        assertThat(response.getBody().message())
            .doesNotContain("bucket", "object key", "NAS", "jdbc");
        assertThat(response.getHeaders().getCacheControl())
            .isEqualTo("no-store");
    }
}
