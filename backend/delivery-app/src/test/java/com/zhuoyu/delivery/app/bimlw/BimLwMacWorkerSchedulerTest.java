package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class BimLwMacWorkerSchedulerTest {
    @Test
    void nestedDiagnosticIncludesOnlySafeCodesAndLocations() {
        var storage = new BusinessException("BIM_ARTIFACT_READ_FAILED", "private object URL", HttpStatus.CONFLICT);
        storage.initCause(new SQLException("private SQL text", "42000", 1146));
        var failure = new IllegalStateException("private connection string", storage);

        assertThat(BimLwMacWorkerScheduler.diagnostic(failure))
            .contains("IllegalStateException@", "BusinessException[BIM_ARTIFACT_READ_FAILED]", "SQLException[1146]")
            .doesNotContain("private", "42000");
    }
}
