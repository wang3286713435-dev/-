package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLw2FormalZeroChangeScriptContractTest {

    private static final Path SCRIPT = Path.of(
        "../../scripts/dev/check-bim-lw2-formal-zero-change.sh"
    ).normalize();
    private static final Path PLAN = Path.of(
        "../../docs/superpowers/plans/2026-08-05-bim-lw2-engine-continuation-implementation-plan.md"
    ).normalize();
    private static final String FIXED_FAILURE = "BIM-LW2 formal integrity guard rejected";

    @Test
    void exposesExplicitModesWithoutClaimingTransientWriteAbsence() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("--before", "--after", "--self-test")
            .contains("BIM_LW2_FORMAL_ZERO_CHANGE_V1")
            .contains("FINAL_STATE_UNCHANGED")
            .contains("provesNoTransientWrites")
            .contains("\"eligible\": False")
            .contains("\"integrityCheckPassed\": status == \"PASS\"")
            .contains("UNKNOWN_ORIGIN")
            .doesNotContain("EXTERNAL_CHANGE_DETECTED")
            .doesNotContain("provesNoWrites");
    }

    @Test
    void pinsAbsoluteBashAndAuditedPythonWithAnIsolatedEnvironment() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .startsWith("#!/bin/bash -p\n")
            .contains("[[ \"${BASH:-}\" == \"/bin/bash\" ]]")
            .contains("[[ \"$-\" == *p* ]]")
            .contains("DEFAULT_DARWIN_PYTHON_BIN=\"/usr/bin/python3\"")
            .contains("DEFAULT_DARWIN_PYTHON_APPROVED_SHA256=")
            .contains("PYTHON_DEVICE", "PYTHON_INODE", "PYTHON_MODE")
            .contains("int(os.environ[\"PYTHON_MODE_VALUE\"], 8)")
            .contains("interpreterPathSha256")
            .contains("invocationIdentity")
            .contains("interpreterIdentity")
            .contains("interpreter_path = os.path.realpath(sys.executable)")
            .contains("export PATH=\"$FIXED_PATH\"")
            .contains("/usr/bin/dirname")
            .contains("/usr/bin/basename")
            .contains("/usr/bin/python3")
            .contains("-I -E -S -")
            .contains("/usr/bin/env -i")
            .doesNotContain("python3 -")
            .doesNotContain("Path(sys.executable) != Path(python_path)")
            .doesNotContain("env=helper_env,\n        )");
    }

    @Test
    void formalRuntimeIdentityIsPortableAndLauncherProvisionedOnLinux()
        throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("detect_host_system")
            .contains("Darwin)")
            .contains("/usr/bin/stat -f '%d:%i:%Lp:%u'")
            .contains("Linux)")
            .contains("/usr/bin/stat -c '%d:%i:%a:%u'")
            .contains("/usr/bin/sha256sum")
            .contains("BIM_LW2_FORMAL_PYTHON_PATH")
            .contains("BIM_LW2_FORMAL_PYTHON_APPROVED_SHA256")
            .contains("launcher-provisioned")
            .contains("/usr/bin/getfacl")
            .doesNotContain("readonly PYTHON_APPROVED_SHA256=\"12bed452");
    }

    @Test
    void privilegedEntrypointIgnoresBashEnvBeforeTheGuardStarts(@TempDir Path tempDir)
        throws Exception {
        Path marker = tempDir.resolve("bash-env-was-executed");
        Path bashEnv = tempDir.resolve("untrusted-bash-env.sh");
        Files.writeString(bashEnv, "touch '" + marker + "'\n");

        Result result = run(Map.of("BASH_ENV", bashEnv.toString()), "--self-test");

        assertThat(result.exitCode()).isZero();
        assertThat(Files.notExists(marker)).isTrue();
    }

    @Test
    void ordinaryModesRejectEverySelfTestFixtureOrCustomHelperControl(@TempDir Path tempDir)
        throws Exception {
        String source = Files.readString(SCRIPT);
        assertThat(source)
            .contains("compgen -v BIM_LW2_FORMAL_")
            .contains("reject_test_controls")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_CONFIG")
            .doesNotContain("SELF_TEST_MODE_VALUE")
            .doesNotContain("REQUESTED_SNAPSHOT_HELPER");

        for (String forbidden : new String[] {
            "BIM_LW2_FORMAL_SELF_TEST_MODE",
            "BIM_LW2_FORMAL_SNAPSHOT_HELPER",
            "BIM_LW2_FORMAL_SNAPSHOT_TEST_FIXTURE",
            "BIM_LW2_FORMAL_ARBITRARY_FIXTURE",
        }) {
            Path state = tempDir.resolve(forbidden + ".json");
            Result result = run(
                Map.of(
                    "BIM_LW2_FORMAL_SNAPSHOT_CONFIG", tempDir.resolve("config").toString(),
                    forbidden, "untrusted"
                ),
                "--before", "--run-id", "bim-lw2-env-reject", "--state", state.toString()
            );
            assertThat(result.exitCode()).isNotZero();
            assertThat(result.output().trim()).isEqualTo(FIXED_FAILURE);
            assertThat(Files.notExists(state)).isTrue();
        }
    }

    @Test
    void selfTestIsInternalPrivateAndNeverEligibleAsFormalEvidence() throws Exception {
        Result result = run(Map.of(), "--self-test");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
            .contains("\"status\":\"PASS\"")
            .contains("\"evidenceMeaning\":\"TEST_ONLY\"")
            .contains("\"testOnly\":true")
            .contains("\"eligible\":false")
            .contains("\"provesNoTransientWrites\":false")
            .contains("\"tests\":5")
            .doesNotContain("BEFORE_CAPTURED")
            .doesNotContain("FINAL_STATE_UNCHANGED");
    }

    @Test
    void selfTestRejectsEveryExternalFormalControl() throws Exception {
        for (String control : new String[] {
            "BIM_LW2_FORMAL_SNAPSHOT_CONFIG",
            "BIM_LW2_FORMAL_SNAPSHOT_HELPER",
            "BIM_LW2_FORMAL_SELF_TEST_MODE",
        }) {
            Result result = run(Map.of(control, "external"), "--self-test");
            assertThat(result.exitCode()).isNotZero();
            assertThat(result.output().trim()).isEqualTo(FIXED_FAILURE);
        }
    }

    @Test
    void passesOnlyTheFrozenConfigurationDescriptorAndRevalidatesItAfterExecution()
        throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("BIM_LW2_FORMAL_SNAPSHOT_CONFIG_FD")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_CONFIG_SHA256")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_CONFIG_DEVICE")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_CONFIG_INODE")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_CONFIG_MODE")
            .contains("pass_fds=(config_fd,)")
            .contains("final_config_identity")
            .contains("final_helper_identity")
            .doesNotContain("FORMAL_READONLY_CONFIG_FILE")
            .doesNotContain("helper_env[key]");
    }

    @Test
    void executesOnlyThePinnedRepositoryHelperBytesThroughThePinnedPythonRuntime()
        throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("SNAPSHOT_HELPER_APPROVED_SHA256=")
            .contains("required_mode=0o644")
            .contains("helper_source.decode")
            .contains("helper_process.communicate(")
            .contains("source_text, timeout=900")
            .contains("start_new_session=True")
            .contains("helper_process is not None and helper_process.poll() is None")
            .contains("os.killpg(helper_process.pid, signal.SIGKILL)")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_TRUSTED_SOURCE_SHA256")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_REPOSITORY_PATH")
            .contains("[os.environ[\"PYTHON_PATH_VALUE\"], \"-I\", \"-E\", \"-S\", \"-\"]")
            .doesNotContain("finally:\n            if helper_process is not None:\n                try:\n                    os.killpg")
            .doesNotContain("[str(helper_path)]")
            .doesNotContain("/dev/fd/");
    }

    @Test
    void stateAndResultBindGuardRuntimeAndCompleteStateReceipt() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("guardIdentity")
            .contains("pythonRuntimeIdentity")
            .contains("beforeGuardIdentity")
            .contains("finalGuardIdentity")
            .contains("beforeSnapshotHelperIdentity")
            .contains("finalSnapshotHelperIdentity")
            .contains("beforePythonRuntimeIdentity")
            .contains("finalPythonRuntimeIdentity")
            .contains("stateSha256")
            .contains("stateDevice")
            .contains("stateInode")
            .contains("stateReceipt")
            .contains("resultSha256")
            .contains("resultDevice")
            .contains("resultInode")
            .contains("beforeSnapshotSha256")
            .contains("afterSnapshotSha256");
    }

    @Test
    void evidenceParentAndArtifactsStayDescriptorRelativeAndNoClobber() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("os.fstat(parent_fd)")
            .contains("dir_fd=parent_fd")
            .contains("follow_symlinks=False")
            .contains("def publish_no_clobber")
            .contains("os.link(")
            .contains(".partial.")
            .contains("os.unlink(partial, dir_fd=parent_fd)")
            .doesNotContain("os.path.lexists(state_path)")
            .doesNotContain("os.stat(state_path");
    }

    @Test
    void unexpectedFailuresExposeOnlyTheFixedMessage() throws Exception {
        String source = Files.readString(SCRIPT);
        Result invalid = run(Map.of(), "--before", "--run-id", "bad", "--state", "/not-used");

        assertThat(source)
            .contains("except BaseException:")
            .contains("print(FIXED_FAILURE, file=sys.stderr)")
            .contains("trap unexpected_failure ERR");
        assertThat(invalid.exitCode()).isNotZero();
        assertThat(invalid.output().trim()).isEqualTo(FIXED_FAILURE);
        assertThat(invalid.output()).doesNotContain("/not-used");
    }

    @Test
    void expectedChangedSnapshotKeepsItsCanonicalJsonAndExitOne() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("if run_guard; then\n      exit 0")
            .contains("status=$?\n      exit \"$status\"");
    }

    @Test
    void planWrapsEveryHeavyRunWithAnAfterTrapAndUsesAbsoluteBash() throws Exception {
        String plan = Files.readString(PLAN);

        assertThat(plan)
            .contains(
                "/bin/bash -p \"$REPO_ROOT/scripts/dev/"
                    + "check-bim-lw2-formal-zero-change.sh\""
            )
            .contains("trap finalize_formal_integrity EXIT")
            .contains("trap 'exit 130' INT")
            .contains("trap 'exit 143' TERM")
            .contains("trap 'exit 129' HUP")
            .contains("`EXIT` trap")
            .contains("`INT`、`TERM`、`HUP` trap")
            .contains("`exit 130`")
            .contains("`exit 143`")
            .contains("`exit 129`")
            .contains("FINAL_STATE_UNCHANGED")
            .contains("provesNoTransientWrites=false")
            .contains("UNKNOWN_ORIGIN")
            .doesNotContain("EXTERNAL_CHANGE_DETECTED")
            .doesNotContain("trap finalize_formal_integrity EXIT INT TERM HUP");
    }

    private static Result run(Map<String, String> environment, String... arguments)
        throws Exception {
        String[] command = new String[arguments.length + 1];
        command[0] = SCRIPT.toAbsolutePath().toString();
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("BIM_LW2_FORMAL_"));
        builder.environment().putAll(environment);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes());
        return new Result(process.waitFor(), output);
    }

    private record Result(int exitCode, String output) {}
}
