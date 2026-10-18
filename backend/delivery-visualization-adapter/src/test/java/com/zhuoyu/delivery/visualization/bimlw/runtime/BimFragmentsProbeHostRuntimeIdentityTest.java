package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimFragmentsProbeHostRuntimeIdentityTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void freezesANonRootIdentityAndOnlyTheRequiredPodmanEnvironment() throws Exception {
        Path home = Files.createDirectory(temporaryDirectory.resolve("home"));
        Path runtime = Files.createDirectory(temporaryDirectory.resolve("runtime"));

        BimFragmentsProbeHostRuntimeIdentity identity =
            new BimFragmentsProbeHostRuntimeIdentity(1001L, 1002L, home, runtime);

        assertThat(identity.containerUser()).isEqualTo("1001:1002");
        assertThat(identity.environment()).containsExactlyInAnyOrderEntriesOf(
            Map.of(
                "HOME",
                home.toRealPath().toString(),
                "XDG_RUNTIME_DIR",
                runtime.toRealPath().toString()
            )
        );
        assertThatThrownBy(() ->
            new BimFragmentsProbeHostRuntimeIdentity(0L, 1002L, home, runtime)
        ).isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID");
    }
}
