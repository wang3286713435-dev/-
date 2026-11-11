package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BimLwV2E1IfcRegenerationScriptContractTest {

    private static final Path CANARY = Path.of(
        "../../scripts/dev/check-bim-lw-v2-two-ifc-e2e.sh"
    ).normalize();
    private static final Path REGENERATION = Path.of(
        "../../scripts/dev/check-bim-lw2-e1-ifc-regeneration.sh"
    ).normalize();
    private static final Path FORMAL_LIFECYCLE = Path.of(
        "../../scripts/dev/check-bim-lw2-e1-formal-lifecycle-offline.sh"
    ).normalize();
    private static final Path CANARY_INTEGRATION = Path.of(
        "src/test/java/com/zhuoyu/delivery/app/"
            + "BimLwV2TwoIfcCandidateEndToEndIntegrationTest.java"
    );
    private static final Path LIVE_RUNTIME_INTEGRATION = Path.of(
        "../delivery-visualization-adapter/src/test/java/com/zhuoyu/delivery/"
            + "visualization/bimlw/runtime/"
            + "RestrictedBimLwV2LiveIfcRuntimeIntegrationTest.java"
    );

    @Test
    void canaryRejectsHistoricalPackagesAndBindsExactRunOwnedInputs()
        throws Exception {
        String source = Files.readString(CANARY);

        assertThat(source)
            .contains("BIM_LW_CANARY2_INPUT_ROOT")
            .contains("validate_run_owned_inputs")
            .contains("77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1")
            .contains("c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9")
            .contains("34639036", "35589609")
            .contains("--self-test")
            .doesNotContain("main-file-18497-fragments-candidate-v4")
            .doesNotContain("main-file-18498-fragments-candidate-v4")
            .doesNotContain("file-18497-locked-attempt-20260725T1130")
            .doesNotContain("file-18498-locked-attempt-20260725T1133");
    }

    @Test
    void offlineSelfTestsCoverAllRunPathEscapeClasses() throws Exception {
        Result canary = run(CANARY, "--self-test");
        Result regeneration = run(REGENERATION, "--self-test");

        assertThat(canary.exitCode()).isZero();
        assertThat(canary.output())
            .contains("BIM_LW2_E1_CANARY_PATH_SELF_TEST_PASS")
            .contains("tests=7")
            .contains("externalResourcesTouched=false");
        assertThat(regeneration.exitCode()).isZero();
        assertThat(regeneration.output())
            .contains("BIM_LW2_E1_REGENERATION_SELF_TEST_PASS")
            .contains("externalResourcesTouched=false");
    }

    @Test
    void realFormalGuardLifecyclePassesAndPreservesChangedSnapshotFailureJson()
        throws Exception {
        // This compiles the native fixture and completes 16 lifecycle scenarios;
        // the scenario deadlines are enforced inside the unchanged script.
        Result lifecycle = run(FORMAL_LIFECYCLE, "--self-test", 120);

        assertThat(lifecycle.exitCode()).isZero();
        assertThat(lifecycle.output())
            .contains("BIM_LW2_E1_FORMAL_LIFECYCLE_OFFLINE_PASS")
            .contains("PASS=16 FAIL=0")
            .contains("externalResourcesTouched=false");
    }

    @Test
    void offlineLifecycleUsesOnePortableFileIdentityHelper() throws Exception {
        String source = Files.readString(FORMAL_LIFECYCLE);

        assertThat(source)
            .contains("portable_file_identity")
            .contains("/usr/bin/stat -f '%d:%i'")
            .contains("/usr/bin/stat -c '%d:%i'")
            .doesNotContain("run_identity=\"$(/usr/bin/stat -f");
    }

    @Test
    void regenerationDefaultsToNotProvisionedAndNeverAcceptsRawStorageCredentials()
        throws Exception {
        String source = Files.readString(REGENERATION);

        assertThat(source)
            .contains("BIM_LW2_E1_NATIVE_LAUNCH")
            .contains("BIM_LW2_E1_SOURCE_EXPORTER")
            .contains("BIM_LW2_E1_ROOTLESS_RUNTIME")
            .contains("BIM_LW2_E1_CANARY_EXECUTOR")
            .contains("BIM_LW2_E1_NATIVE_LAUNCHER")
            .contains("--consume-purpose-v1")
            .contains("EXPORT_EXACT_SOURCE_SET")
            .contains("RUN_TWO_IFC_CANARY")
            .contains("--authorized-source-count 2")
            .contains("--capability-fd 9")
            .contains("--capability-fd 10")
            .contains("8<&- 10<&- 11>&- 12<&-")
            .contains("8<&- 9<&- 11>&-")
            .contains("exec 9<&-")
            .contains("exec 10<&-")
            .contains("/bin/chmod 0400 \"$source_18497\" \"$source_18498\"")
            .contains("source_mode_mismatch")
            .contains("--launch-receipt-fd 7")
            .contains("--canary-script-fd 12")
            .contains("stat_device")
            .contains("stat_inode")
            .contains("HOME=\"$expected_root/home\"")
            .contains("umask 077")
            .contains("@sha256:")
            .contains("NOT_PROVISIONED")
            .doesNotContain("mvnw")
            .doesNotContain("git -C")
            .doesNotContain("rm -rf")
            .doesNotContain("BIM_LW_SOURCE_DB_PASSWORD")
            .doesNotContain("BIM_LW_SOURCE_MINIO_SECRET_KEY")
            .doesNotContain("RUN_REAL_SOURCE_READ")
            .doesNotContain("check-bim-lw-objectification-read-port.sh");

        Result result = run(REGENERATION, "--run");
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("NOT_PROVISIONED");
    }

    @Test
    void regenerationChildNeverDeletesTheRunRootAfterPublishingCompletion()
        throws Exception {
        String source = Files.readString(REGENERATION);
        String nativeRun = source.substring(
            source.indexOf("native_run()"),
            source.indexOf("case \"${1:-}\"")
        );

        assertThat(nativeRun)
            .contains("BIM_LW2_E1_NATIVE_CHILD_COMPLETE_V1")
            .doesNotContain("trap cleanup EXIT")
            .doesNotContain("--cleanup-owned-tree-v1")
            .doesNotContain("cleanup() {");
    }

    @Test
    void javaCanaryRevalidatesTheSameRunOwnedSourceAndPackageTree()
        throws Exception {
        String source = Files.readString(CANARY_INTEGRATION);

        assertThat(source)
            .contains("BIM_LW_CANARY2_INPUT_ROOT")
            .contains("attempts/18497/input/source.ifc")
            .contains("attempts/18498/input/source.ifc")
            .contains("fragments-candidate-stage/", "candidate-package")
            .contains("requireRunOwnedInputs")
            .contains("--label=com.zhuoyu.bim-lw.role=probe")
            .contains("List.of(\n                    \"/usr/bin/true\"")
            .doesNotContain("EXACT_PACKAGE_18497")
            .doesNotContain("EXACT_SOURCE_18497")
            .doesNotContain("candidate-v4");
    }

    @Test
    void canaryUsesPrebuiltRunnerAndExactIdentityCheckedCleanup()
        throws Exception {
        String source = Files.readString(CANARY);

        assertThat(source)
            .contains("BIM_LW_CANARY2_NATIVE_EXECUTOR")
            .contains("BIM_LW_CANARY2_PREBUILT_TEST_RUNNER")
            .contains("--execute-two-ifc-v1")
            .contains("[[ \"$#\" == 1 && \"$1\" == \"--execute-two-ifc-v1\" ]]")
            .contains("/usr/bin/env -i PATH=\"$SYSTEM_PATH\"")
            .contains("HOME=\"$BIM_LW_CANARY2_HOST_HOME\"")
            .contains("BIM_LW_CANARY2_MYSQL_URL=\"$BIM_LW_CANARY2_MYSQL_URL\"")
            .contains("BIM_LW_CANARY2_MINIO_ENDPOINT=\"$BIM_LW_CANARY2_MINIO_ENDPOINT\"")
            .contains("BIM_LW_CANARY2_INPUT_ROOT=\"$BIM_LW_CANARY2_INPUT_ROOT\"")
            .contains("BIM_LW_CANARY2_XDG_RUNTIME_DIR=\"$BIM_LW_CANARY2_XDG_RUNTIME_DIR\"")
            .contains("container_identity_matches")
            .contains("container_identity_absent")
            .contains("role_label_absent")
            .contains("cid_file_matches")
            .contains("actual_id", "actual_name", "actual_run", "actual_role")
            .contains("com.zhuoyu.bim-lw.role=mysql")
            .contains("com.zhuoyu.bim-lw.role=minio")
            .contains("--cleanup-owned-tree-v1")
            .contains("--kind canary2")
            .contains("! -e \"$BIM_LW_CANARY2_WORK_ROOT\"")
            .contains("! -e \"$EXPECTED_MYSQL_CID_FILE\"")
            .contains("! -e \"$EXPECTED_MINIO_CID_FILE\"")
            .doesNotContain("mvnw")
            .doesNotContain("HOME=/tmp")
            .doesNotContain("rm -rf");
    }

    @Test
    void liveRuntimeRegeneratesBothExactIfcsOnlyWithRootlessPodman()
        throws Exception {
        String source = Files.readString(LIVE_RUNTIME_INTEGRATION);

        assertThat(source)
            .contains("@ParameterizedTest")
            .contains("BIM_LW_LIVE_IFC_SOURCE_18497")
            .contains("BIM_LW_LIVE_IFC_SOURCE_18498")
            .contains("BIM_LW_LIVE_RUN_ID")
            .contains("BIM_LW_LIVE_RUN_ROOT")
            .contains("BimLwContainerRuntimeKind.PODMAN_ROOTLESS")
            .contains("fragments-candidate-stage/candidate-package")
            .contains("Map<String, String> firstPackage = packageDigests(")
            .contains("deleteExactOutputRoot(outputRoot, attemptRoot)")
            .contains("assertThat(result).hasSize(9)")
            .contains("containsExactlyEntriesOf(firstPackage)")
            .contains("NOT_PROVISIONED")
            .doesNotContain("DOCKER_DESKTOP_CANDIDATE")
            .doesNotContain("@TempDir");
    }

    private static Result run(Path script, String argument) throws Exception {
        return run(script, argument, 30);
    }

    private static Result run(Path script, String argument, long timeoutSeconds) throws Exception {
        Path output = Files.createTempFile("ifc-contract-output-", ".log",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Process process = new ProcessBuilder(
                "/bin/bash",
                "-p",
                script.toAbsolutePath().normalize().toString(),
                argument
            )
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
            try {
                assertThat(process.waitFor(timeoutSeconds, TimeUnit.SECONDS)).isTrue();
            } finally {
                if (process.isAlive()) {
                    var descendants = process.descendants().toList();
                    descendants.reversed().stream().filter(ProcessHandle::isAlive)
                        .forEach(ProcessHandle::destroy);
                    process.destroy();
                    if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
                    descendants.reversed().stream().filter(ProcessHandle::isAlive)
                        .forEach(ProcessHandle::destroyForcibly);
                    process.waitFor(5, TimeUnit.SECONDS);
                }
            }
            return new Result(process.exitValue(), Files.readString(output, StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(output);
        }
    }

    private record Result(int exitCode, String output) {}
}
