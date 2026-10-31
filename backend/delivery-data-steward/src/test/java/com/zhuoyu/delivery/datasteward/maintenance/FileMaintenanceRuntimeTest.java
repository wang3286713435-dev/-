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

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
            try (var ignored = FileMaintenanceRuntime.open(directory, new ObjectMapper(), build)) { }
        }).isInstanceOf(IllegalStateException.class);
    }
}
