package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileMaintenanceRuntimeTest {
    @TempDir Path directory;
    private final String build = "a".repeat(64);

    @Test
    void missingStateStartsQuiescentAndAnUnexpectedRestartNeverReopens() {
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            assertThat(runtime.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
            runtime.gate().resume(runtime.gate().snapshot().rowVersion());
            assertThat(runtime.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.OPEN);
        }
        try (var restarted = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            assertThat(restarted.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        }
    }

    @Test
    void shutdownWithOutstandingWorkStillRequiresRecoveryAfterRestart() {
        var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build);
        runtime.gate().resume(runtime.gate().snapshot().rowVersion());
        var permit = runtime.gate().enter(FileWorkGate.Kind.STORE_WRITE);
        runtime.shutdown();
        // Even a late permit close must not change the next owner's state.
        try (var restarted = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            permit.close();
            assertThat(restarted.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        }
    }

    @Test
    void orderlyShutdownDoesNotEraseAnExistingRecoveryRequirement() {
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            runtime.gate().resume(runtime.gate().snapshot().rowVersion());
        }
        var recovering = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build);
        recovering.shutdown();
        try (var restarted = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            assertThat(restarted.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        }
    }

    @Test
    void aCleanQuiescentHandoverStartsClosedWithANewOwner() {
        String first;
        long epoch;
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            first = runtime.runId();
            epoch = runtime.gate().snapshot().rowVersion();
        }
        try (var restarted = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            assertThat(restarted.runId()).isNotEqualTo(first);
            assertThat(restarted.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
            assertThat(restarted.gate().snapshot().rowVersion()).isEqualTo(epoch + 1);
        }
    }

    @Test
    void restoringAnOldQuiescentStateAfterProcessExitCannotEraseTheLaterOpenGeneration() throws Exception {
        byte[] old;
        try (var runtime = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            old = java.nio.file.Files.readAllBytes(directory.resolve("state.json"));
            runtime.gate().resume(runtime.gate().snapshot().rowVersion());
        }
        java.nio.file.Files.write(directory.resolve("state.json"), old);

        try (var recovered = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) {
            assertThat(recovered.gate().snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
            assertThat(recovered.gate().snapshot().rowVersion()).isEqualTo(3);
        }
    }
}
