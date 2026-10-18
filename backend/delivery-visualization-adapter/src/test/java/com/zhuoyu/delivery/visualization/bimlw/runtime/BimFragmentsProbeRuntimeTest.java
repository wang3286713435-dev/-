package com.zhuoyu.delivery.visualization.bimlw.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResult;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimFragmentsProbeRuntimeTest {

    private static final String SHA = "a".repeat(64);
    private static final String WORKER = "sha256:" + "b".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @Test
    void parsesOnlyTheStableNoFollowResultFile() throws Exception {
        Path resultPath = temporaryDirectory.resolve("result.json");
        Files.writeString(resultPath, validJson(), StandardCharsets.UTF_8);
        BimFragmentsProbeRuntime runtime = runtime(resultPath);

        BimFragmentsProbeResult result = runtime.probe(invocation());

        assertThat(result.inputSha256()).isEqualTo(SHA);
        assertThat(result.inputSizeBytes()).isEqualTo(955L);
        assertThat(result.components()).hasSize(1);
    }

    @Test
    void rejectsASymlinkedResultEvenWhenItsTargetContainsValidJson() throws Exception {
        Path target = temporaryDirectory.resolve("target.json");
        Files.writeString(target, validJson(), StandardCharsets.UTF_8);
        Path resultPath = temporaryDirectory.resolve("result-link.json");
        Files.createSymbolicLink(resultPath, target);

        assertThatThrownBy(() -> runtime(resultPath).probe(invocation()))
            .isInstanceOf(BimFragmentsProbeRuntimeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
    }

    private BimFragmentsProbeRuntime runtime(Path resultPath) {
        BimFragmentsProbeCommand command = new BimFragmentsProbeCommand(
            List.of("/podman", "run"),
            List.of("/podman", "rm", "--force", "--ignore", "probe-name"),
            resultPath,
            SHA,
            955L,
            WORKER
        );
        return new BimFragmentsProbeRuntime(
            ignored -> command,
            ignored -> {
            },
            new BimFragmentsProbeResultParser()
        );
    }

    private BimFragmentsProbeInvocation invocation() {
        return new BimFragmentsProbeInvocation(
            temporaryDirectory,
            temporaryDirectory,
            temporaryDirectory.resolve("model.frag"),
            temporaryDirectory,
            SHA,
            955L,
            new BimLwV2ContainerExecutionScope(
                "runtime-test",
                "sha256:" + "8".repeat(64),
                "sha256:" + "9".repeat(64)
            ),
            () -> true
        );
    }

    private static String validJson() {
        return """
            {
              "schemaVersion":"bim-lw-fragments-probe/1",
              "workerBuildId":"%s",
              "input":{"sha256":"%s","sizeBytes":955},
              "safeMetadataEvidence":{
                "schemaVersion":"bim-lw-safe-metadata-evidence/1",
                "scanned":true,
                "violations":0
              },
              "components":[{
                "localId":16,
                "sourceStableId":"GUID-A",
                "ifcClass":"IfcWall"
              }],
              "triangleCount":12,
              "bounds":{"minimum":[0,0,0],"maximum":[1,1,1]}
            }
            """.formatted(WORKER, SHA);
    }
}
