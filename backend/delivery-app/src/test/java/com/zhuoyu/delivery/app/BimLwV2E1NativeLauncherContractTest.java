package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLwV2E1NativeLauncherContractTest {

    private static final Path SOURCE = Path.of(
        "../../scripts/dev/native/bim-lw2-e1-launcher.c"
    ).normalize();
    private static final Path BUILD = Path.of(
        "../../scripts/dev/build-bim-lw2-e1-launcher.sh"
    ).normalize();

    @TempDir
    Path temporaryDirectory;

    @Test
    void nativeLauncherOwnsOneTimeAuthorizationAndPurposeBoundCapabilities()
        throws Exception {
        assertThat(SOURCE).exists();
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("geteuid() != 0")
            .contains("getuid() == 0")
            .contains("E1_CONSUMPTION_HELPER_SHA256 \"UNCONFIGURED\"")
            .contains("BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_REQUEST_V3")
            .contains("BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_RECEIPT_V3")
            .contains("--signed-iam-receipt")
            .contains("--signed-iam-receipt-sha256")
            .contains("signedIamReceiptSnapshot")
            .contains("signedIamReceiptSha256")
            .contains("\\\"projectId\\\":505")
            .contains("E1_TWO_IFC_REGENERATION")
            .contains("exact_unique_json_string_field(")
            .contains("--consume-v1")
            .contains("EXPORT_EXACT_SOURCE_SET")
            .contains("RUN_TWO_IFC_CANARY")
            .contains("exporterCapabilitySha256")
            .contains("canaryCapabilitySha256")
            .contains("strcmp(exporter_capability, canary_capability) == 0")
            .contains("O_CREAT | O_EXCL | O_NOFOLLOW")
            .contains("fsync(receipt_fd)")
            .contains("fsync(root_fd)")
            .contains("BIM_LW2_E1_NATIVE_SUMMARY_V1")
            .contains("BIM_LW2_E1_ARTIFACT_RECEIPT_V1")
            .contains("validate_run_artifact_receipt(")
            .contains("artifactPackageReceiptSha256")
            .contains("launchReceiptSha256")
            .contains("authorizationSnapshot")
            .contains("iamSnapshot")
            .contains("e0Snapshot")
            .contains("formalSnapshotConfigPathSha256")
            .contains("formalSnapshotConfigSha256")
            .contains("formalStateRootDevice")
            .contains("formalStateRootInode")
            .contains("formalGuardPathSha256")
            .contains("formalGuardSha256")
            .contains("formalGuardDevice")
            .contains("formalGuardInode")
            .contains("formalSnapshotHelperPathSha256")
            .contains("formalSnapshotHelperSha256")
            .contains("formalSnapshotHelperDevice")
            .contains("formalSnapshotHelperInode")
            .contains("canaryExecutor")
            .contains("prebuiltTestRunner")
            .contains("rootlessRuntime")
            .contains("\\\"worker\\\":\\\"OFF")
            .contains("\\\"release\\\":\\\"NOT_RELEASED")
            .doesNotContain("getenv(")
            .doesNotContain("system(")
            .doesNotContain("popen(");
    }

    @Test
    void productionLaunchIsCompiledForOneDedicatedNonLoginWorkerIdentity()
        throws Exception {
        String source = Files.readString(SOURCE);
        String build = Files.readString(BUILD);

        assertThat(source)
            .contains("E1_WORKER_ACCOUNT")
            .contains("E1_WORKER_UID")
            .contains("E1_WORKER_GID")
            .contains("E1_WORKER_HOME")
            .contains("E1_WORKER_SHELL")
            .contains("getpwnam_r(")
            .contains("getpwuid_r(")
            .contains("getgrgid_r(")
            .contains("getgroups(0, NULL)")
            .contains("getgrouplist(")
            .contains("group_count != 0")
            .contains("account_group_count != 1")
            .contains("getegid() != (gid_t)E1_WORKER_GID")
            .contains("is_safe_canonical_absolute_path(")
            .contains("setgroups(0, NULL)")
            .contains("permanently_drop_privileges(")
            .contains("\\\"inheritedSupplementaryGroupCount\\\":%d");
        assertThat(build)
            .contains("WORKER_ACCOUNT")
            .contains("WORKER_UID")
            .contains("WORKER_GID")
            .contains("WORKER_HOME")
            .contains("WORKER_SHELL")
            .contains("-DE1_WORKER_ACCOUNT")
            .contains("-DE1_WORKER_UID")
            .contains("-DE1_WORKER_GID")
            .contains("-DE1_WORKER_HOME")
            .contains("-DE1_WORKER_SHELL")
            .contains("is_canonical_absolute_path")
            .contains("*/.")
            .contains("*/..");
    }

    @Test
    void productionLauncherPinsTheHostPythonRuntimeForTheFormalGuard()
        throws Exception {
        String source = Files.readString(SOURCE);
        String build = Files.readString(BUILD);

        assertThat(source)
            .contains("E1_FORMAL_PYTHON_PATH")
            .contains("E1_FORMAL_PYTHON_SHA256")
            .contains("formal_python")
            .contains("BIM_LW2_FORMAL_PYTHON_PATH=")
            .contains("BIM_LW2_FORMAL_PYTHON_APPROVED_SHA256=")
            .contains("FORMAL_RUNTIME_TRUST=launcher-provisioned");
        assertThat(build)
            .contains("FORMAL_PYTHON_PATH")
            .contains("FORMAL_PYTHON_SHA256")
            .contains("-DE1_FORMAL_PYTHON_PATH")
            .contains("-DE1_FORMAL_PYTHON_SHA256");
    }

    @Test
    void buildRejectsNonCanonicalWorkerHomeAndNonNologinShell()
        throws Exception {
        Path invalidHomeOutput = temporaryDirectory.resolve("invalid-home");
        Result invalidHome = buildWithWorkerIdentity(
            invalidHomeOutput, "/var//empty", "/usr/sbin/nologin"
        );
        assertThat(invalidHome.exitCode()).isNotZero();
        assertThat(invalidHomeOutput).doesNotExist();

        Path invalidShellOutput = temporaryDirectory.resolve("invalid-shell");
        Result invalidShell = buildWithWorkerIdentity(
            invalidShellOutput, "/var/empty", "/usr/sbin/bash"
        );
        assertThat(invalidShell.exitCode()).isNotZero();
        assertThat(invalidShellOutput).doesNotExist();
    }

    @Test
    void productionLaunchGuardsTheHardCodedProcTreeAndPublishesAReceipt()
        throws Exception {
        String source = Files.readString(SOURCE);
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        assertThat(source)
            .contains("#define E1_PROC_ROOT \"/proc\"")
            .contains("PR_SET_CHILD_SUBREAPER")
            .contains("scan_worker_processes(")
            .contains("PROCESS_SCAN_STARTUP")
            .contains("PROCESS_SCAN_EXECUTION")
            .contains("PROCESS_SCAN_POST_CLEANUP")
            .contains("kill(-child, SIGKILL)")
            .contains("BIM_LW2_E1_PROCESS_ISOLATION_RECEIPT_V1")
            .contains("processIsolationReceiptSha256")
            .doesNotContain("getenv(\"BIM_LW2_E1_PROC_ROOT\")");
        assertThat(launch.indexOf("PROCESS_SCAN_STARTUP"))
            .isLessThan(launch.indexOf("run_formal_before("));
        assertThat(launch.indexOf("PROCESS_SCAN_POST_CLEANUP"))
            .isLessThan(launch.indexOf("BIM_LW2_E1_NATIVE_SUMMARY_V1"));
    }

    @Test
    void parentQuiescesEveryWorkerProcessBeforeReceiptsCleanupAndFormalAfter()
        throws Exception {
        String source = Files.readString(SOURCE);
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        int quiesce = launch.indexOf("quiesce_active_worker_processes()");
        int canaryReceipt = launch.indexOf("validate_run_canary_receipt(");
        int artifactReceipt = launch.indexOf("validate_run_artifact_receipt(");
        int cleanup = launch.indexOf("cleanup_active_run_root();");
        int formalAfter = launch.indexOf("run_formal_after(true");

        assertThat(quiesce).isNotNegative();
        assertThat(quiesce).isLessThan(canaryReceipt);
        assertThat(quiesce).isLessThan(artifactReceipt);
        assertThat(quiesce).isLessThan(cleanup);
        assertThat(quiesce).isLessThan(formalAfter);
        assertThat(source)
            .contains("SIGTERM")
            .contains("SIGKILL")
            .contains("pidfd_open")
            .contains("pidfd_send_signal")
            .contains("start_time");
    }

    @Test
    void launcherPinsEveryExecutableAndFreezesUserMutableScripts()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("E1_SOURCE_EXPORTER_PATH")
            .contains("E1_ROOTLESS_RUNTIME_PATH")
            .contains("E1_CANARY_EXECUTOR_PATH")
            .contains("E1_CANARY_RUNNER_PATH")
            .contains("E1_CANARY_RUNNER_SHA256")
            .contains("E1_FORMAL_STATE_ANCHOR")
            .contains("exact_formal_state_root_layout")
            .contains("derive_formal_state_root_path")
            .contains("bind_user_file(options.formal_guard")
            .contains("bind_user_file(options.formal_snapshot_helper")
            .contains("source /dev/fd/3")
            .contains("formal_guard_bound_path")
            .contains("--formal-guard-offline-probe-v1")
            .contains("finalize_armed_failure")
            .contains("create_root_snapshot(")
            .contains("strcmp(digest, binding->sha256) != 0")
            .contains("/dev/fd/8")
            .contains("E1_CANARY_SCRIPT_FD")
            .contains("bind_running_launcher")
            .contains("verify_binding(&launcher)")
            .contains("verify_snapshot(&canary_runner_snapshot")
            .contains("JAVA_TOOL_OPTIONS")
            .contains("JDK_JAVA_OPTIONS")
            .contains("every MAVEN_* value")
            .contains("GIT_DIR")
            .contains("GIT_WORK_TREE")
            .contains("execve(E1_BASH_PATH, bash_argv, clean_environment)")
            .doesNotContain("E1_REPOSITORY_ROOT")
            .doesNotContain("E1_MAVEN_WRAPPER_PATH")
            .doesNotContain("E1_FORMAL_STATE_HELPER_PATH")
            .doesNotContain("E1_FORMAL_STATE_HELPER_SHA256")
            .doesNotContain("MAVEN_OPTS=");
    }

    @Test
    void privilegedLaunchBindsTheInstalledExecutableInsteadOfArgvZero()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("E1_NATIVE_LAUNCHER_PATH")
            .contains("resolve_running_executable")
            .contains("self_info.st_dev != binding->info.st_dev")
            .contains("self_info.st_ino != binding->info.st_ino")
            .doesNotContain("bind_running_launcher(argv[0]");
    }

    @Test
    void droppedChildUsesItsBoundRunRootForHomeAndWorkingDirectory()
        throws Exception {
        String source = Files.readString(SOURCE);
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        assertThat(launch)
            .contains("mkdirat(run_root_fd, \"home\", 0700)")
            .contains("fchdir(E1_RUN_ROOT_FD)")
            .contains("HOME=%s/%s/home")
            .doesNotContain("(char *)\"HOME=/tmp\"");
    }

    @Test
    void formalBeforePrecedesAuthorizationAndEveryRootPublication()
        throws Exception {
        String source = Files.readString(SOURCE);
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        assertThat(launch.indexOf("run_formal_before("))
            .isLessThan(launch.indexOf("run_trusted_helper("));
        assertThat(launch.indexOf("run_trusted_helper("))
            .isLessThan(launch.indexOf("create_root_snapshot("));
        assertThat(launch.indexOf("run_formal_before("))
            .isLessThan(launch.indexOf("create_root_snapshot("));
        assertThat(launch.indexOf("run_formal_before("))
            .isLessThan(launch.indexOf("create_root_file("));
    }

    @Test
    void formalGuardUsesOnlyTheRealBeforeAfterProtocolAndCanonicalSchemas()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("(char *)\"--before\"")
            .contains("(char *)\"--after\"")
            .contains("BIM_LW2_FORMAL_ZERO_CHANGE_V1")
            .contains("BIM_LW2_FORMAL_ZERO_CHANGE_RESULT_V1")
            .contains("BEFORE_CAPTURED")
            .contains("FINAL_STATE_UNCHANGED")
            .contains("BIM_LW2_FORMAL_SNAPSHOT_CONFIG=%s")
            .doesNotContain("--snapshot-v1")
            .doesNotContain("BIM_LW2_E1_FORMAL_STATE_V1");
    }

    @Test
    void authorizationAndEveryReceiptBindTheExactCanaryExecutables()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("canaryExecutorPathSha256")
            .contains("canaryExecutorSha256")
            .contains("canaryExecutorDevice")
            .contains("canaryExecutorInode")
            .contains("canaryExecutorSize")
            .contains("canaryExecutorMode")
            .contains("prebuiltTestRunnerPathSha256")
            .contains("prebuiltTestRunnerSha256")
            .contains("prebuiltTestRunnerDevice")
            .contains("prebuiltTestRunnerInode")
            .contains("prebuiltTestRunnerSize")
            .contains("prebuiltTestRunnerMode")
            .contains("authorizedCanaryExecutor")
            .contains("authorizedPrebuiltTestRunner")
            .contains("canary_executor_snapshot")
            .contains("canary_runner_snapshot");
    }

    @Test
    void canonicalFormalFailureIsFullyValidatedAndStillFailsClosed()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("canonical_after_receipt(")
            .contains("validate_formal_result_file(")
            .contains("strict_top_level_json_field_span(")
            .contains("beforeSnapshotHelperIdentity")
            .contains("finalSnapshotHelperIdentity")
            .contains("changedScopes")
            .contains("differenceOrigin")
            .contains("extended_acl_fd_state(result_fd)")
            .contains("formal_guard_last_failure_canonical")
            .contains("--formal-canonical-fail-offline-probe-v1")
            .contains("canonical FAIL remained fail closed");
    }

    @Test
    void parentRemovesItsExactRunRootWhenSetupOrChildExecutionFails()
        throws Exception {
        String source = Files.readString(SOURCE);
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        assertThat(source)
            .contains("static void cleanup_run_root_before_exit(")
            .contains("static void cleanup_active_run_root(")
            .contains("arm_run_root_cleanup(options.run_id, &run_info)")
            .contains("errno == ENOENT");
        assertThat(launch)
            .contains("if (!child_success) {")
            .contains("validate_run_canary_receipt(")
            .contains("validate_run_artifact_receipt(")
            .contains("cleanup_active_run_root();")
            .contains("if (!run_formal_after(true, after_receipt_sha256))");
        assertThat(launch.indexOf("validate_run_canary_receipt("))
            .isLessThan(launch.indexOf("cleanup_active_run_root();"));
        assertThat(launch.indexOf("validate_run_artifact_receipt("))
            .isLessThan(launch.indexOf("cleanup_active_run_root();"));
        assertThat(launch)
            .contains("\\\"canaryReceiptSha256\\\":\\\"%s\\\"")
            .contains("\\\"artifactPackageReceiptSha256\\\":\\\"%s\\\"")
            .contains("\\\"canaryExecutor\\\":{\\\"pathSha256\\\":\\\"%s\\\"")
            .contains("\\\"prebuiltTestRunner\\\":{\\\"pathSha256\\\":\\\"%s\\\"");
        assertThat(source.indexOf("cleanup_active_run_root();"))
            .isLessThan(source.indexOf("run_formal_after(false"));
    }

    @Test
    void artifactVerificationReceiptIsDurableBeforeCleanupAndFinalPass()
        throws Exception {
        String source = Files.readString(SOURCE);
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        int validation = launch.indexOf("validate_run_artifact_receipt(");
        int retainedReceipt = launch.indexOf(
            "const int retained_artifact_receipt_fd = create_root_file(",
            validation
        );
        int cleanup = launch.indexOf("cleanup_active_run_root();", validation);
        int formalAfter = launch.indexOf("run_formal_after(true", cleanup);
        int passSummary = launch.indexOf("BIM_LW2_E1_NATIVE_SUMMARY_V1");

        assertThat(source)
            .contains("\\\"status\\\":\\\"ARTIFACTS_VERIFIED\\\"")
            .contains("(info.st_mode & 07777U) != 0400")
            .contains("retained artifact receipt identity changed");
        assertThat(validation).isNotNegative();
        assertThat(retainedReceipt).isGreaterThan(validation);
        assertThat(cleanup).isGreaterThan(retainedReceipt);
        assertThat(formalAfter).isGreaterThan(cleanup);
        assertThat(passSummary).isGreaterThan(formalAfter);
    }

    @Test
    void artifactHashingRechecksEveryFileAndItsContainingPackage()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("same_artifact_identity(")
            .contains("artifact_package_identity_is_stable(")
            .contains("artifact_directory_is_exact(package_fd)")
            .contains("package_fd, \".\", O_RDONLY | O_DIRECTORY | O_NOFOLLOW")
            .doesNotContain("const int scan_fd = dup(package_fd)")
            .contains("open_artifact_package_directory(")
            .contains("run_root_fd, file_id, owner")
            .contains("before.st_ctime")
            .contains("current.st_ctime")
            .contains("before.st_mtime")
            .contains("current.st_mtime");
        assertThat(count(source, "artifact_directory_is_exact(package_fd)"))
            .isGreaterThanOrEqualTo(2);
    }

    @Test
    void artifactDirectoriesFilesAndReceiptsRejectExtendedAclsOnLinux()
        throws Exception {
        String source = Files.readString(SOURCE);
        String validation = source.substring(
            source.indexOf("static void validate_run_artifact_receipt("),
            source.indexOf("static int run_launch(")
        );
        String rootPublication = source.substring(
            source.indexOf("static int create_root_file("),
            source.indexOf("static char *read_bounded(")
        );

        assertThat(source)
            .contains("#include <sys/xattr.h>")
            .contains("system.posix_acl_access")
            .contains("system.posix_acl_default")
            .contains("fgetxattr(descriptor")
            .contains("errno != ENODATA")
            .contains("extended_acl_fd_state(package_fd)")
            .contains("extended_acl_fd_state(descriptor)");
        assertThat(validation).contains("extended_acl_fd_state(descriptor)");
        assertThat(rootPublication)
            .contains("extended_acl_fd_state(receipt_fd)")
            .contains("extended_acl_fd_state(read_fd)");
    }

    @Test
    void terminationSignalsAreForwardedAndCannotProduceAPassSummary()
        throws Exception {
        String source = Files.readString(SOURCE);
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        assertThat(source)
            .contains("sigaction(SIGINT")
            .contains("sigaction(SIGTERM")
            .contains("sigaction(SIGHUP")
            .contains("kill(child, signal_number)")
            .contains("formal_guard_after_attempted")
            .contains("termination_signal == 0");
        assertThat(launch.indexOf("run_formal_after(true"))
            .isLessThan(launch.indexOf("BIM_LW2_E1_NATIVE_SUMMARY_V1"));
    }

    @Test
    void failureAndSignalFinalizationQuiesceBeforeCleanupOrFormalAfter()
        throws Exception {
        String source = Files.readString(SOURCE);
        String finalizeFailure = source.substring(
            source.indexOf("static void finalize_armed_failure(void)"),
            source.indexOf("static const uint32_t SHA256_K")
        );
        String launch = source.substring(
            source.indexOf("static int run_launch("),
            source.indexOf("static int self_test(")
        );

        int quiesce = finalizeFailure.indexOf(
            "quiesce_active_worker_processes()"
        );
        int cleanup = finalizeFailure.indexOf("cleanup_active_run_root()");
        int formalAfter = finalizeFailure.indexOf("run_formal_after(false");
        assertThat(quiesce).isNotNegative();
        assertThat(cleanup).isGreaterThan(quiesce);
        assertThat(formalAfter).isGreaterThan(cleanup);
        assertThat(finalizeFailure)
            .contains("if (quiesced)")
            .contains("if (quiesced && formal_guard_armed");

        int childResult = launch.indexOf("const bool child_success");
        int launchQuiesce = launch.indexOf(
            "quiesce_active_worker_processes()", childResult
        );
        int childFailure = launch.indexOf("if (!child_success)", childResult);
        assertThat(launchQuiesce).isGreaterThan(childResult);
        assertThat(childFailure).isGreaterThan(launchQuiesce);
        assertThat(source)
            .contains("termination_signal = signal_number")
            .contains("E1 child failed closed");
    }

    private static int count(String source, String fragment) {
        int count = 0;
        int offset = 0;
        while ((offset = source.indexOf(fragment, offset)) >= 0) {
            count++;
            offset += fragment.length();
        }
        return count;
    }

    @Test
    void nativeCleanupUsesDirectoryDescriptorsAndNeverFollowsLinks()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("--cleanup-owned-tree-v1")
            .contains("E1_TMP_ROOT, O_RDONLY | O_DIRECTORY | O_NOFOLLOW")
            .contains("fstatat(")
            .contains("AT_SYMLINK_NOFOLLOW")
            .contains("renameat(")
            .contains("unlinkat(")
            .contains("AT_REMOVEDIR")
            .doesNotContain("rm -rf");
    }

    @Test
    void externalCleanupCommandCannotDeleteTheParentOwnedE1RunRoot()
        throws Exception {
        String source = Files.readString(SOURCE);
        String dispatch = source.substring(
            source.indexOf("if (argc == 10 && strcmp(argv[1], "
                + "\"--cleanup-owned-tree-v1\") == 0)"),
            source.indexOf("return run_launch(argc, argv)")
        );

        assertThat(dispatch)
            .contains("strcmp(kind, \"e1\") == 0")
            .contains("E1 run-root cleanup is parent-owned")
            .contains("return cleanup_owned_tree(kind, run_id, device, inode, true)");
        assertThat(dispatch.indexOf("E1 run-root cleanup is parent-owned"))
            .isLessThan(dispatch.indexOf("return cleanup_owned_tree"));
    }

    @Test
    void parentCleanupRetainsPrivilegeForReceiptsAndFormalAfter()
        throws Exception {
        String source = Files.readString(SOURCE);
        String cleanup = source.substring(
            source.indexOf("static int cleanup_owned_tree("),
            source.indexOf("static void arm_run_root_cleanup(")
        );

        assertThat(cleanup)
            .contains("bool external_request")
            .contains("if (external_request")
            .contains("permanently_drop_privileges(real_uid, real_gid)")
            .contains("cleanup_owned_tree(\"e1\", run_id, device, inode, false)");
        assertThat(source)
            .contains("cleanup_owned_tree(kind, run_id, device, inode, true)");
    }

    @Test
    void fixedBuildProducesAnUnconfiguredFailClosedBinary() throws Exception {
        assertThat(BUILD).exists();
        String buildSource = Files.readString(BUILD);
        assertThat(buildSource)
            .contains("/usr/bin/clang")
            .contains("-std=c17")
            .contains("-Werror")
            .contains("-fstack-protector-strong")
            .contains("-DE1_CANARY_RUNNER_SHA256")
            .contains("-DE1_MYSQL_IMAGE")
            .contains("-DE1_MINIO_IMAGE")
            .contains("-Wl,-pie")
            .doesNotContain("command -v")
            .doesNotContain("eval ");

        Path binary = temporaryDirectory.resolve("bim-lw2-e1-launcher");
        Process build = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            binary.toString()
        ).redirectErrorStream(true).start();
        assertThat(build.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(new String(
            build.getInputStream().readAllBytes(), StandardCharsets.UTF_8
        )).isEmpty();
        assertThat(build.exitValue()).isZero();
        assertThat(binary).isRegularFile().isExecutable();

        Process launch = new ProcessBuilder(
            binary.toString(), "--launch-v1"
        ).redirectErrorStream(true).start();
        assertThat(launch.waitFor(15, TimeUnit.SECONDS)).isTrue();
        String output = new String(
            launch.getInputStream().readAllBytes(), StandardCharsets.UTF_8
        );
        assertThat(launch.exitValue()).isNotZero();
        assertThat(output).contains("NOT_PROVISIONED");
    }

    @Test
    void nativeChildActuallyInheritsOnlyTheFixedDescriptorAllowList()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-fd-isolation");

        Result result = run(binary, "--fd-isolation-self-test");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).isEqualTo(
            "BIM_LW2_E1_FD_ISOLATION_SELF_TEST_PASS "
                + "fds=0,1,2,7,8,9,10,11,12,14\n"
        );
    }

    @Test
    void fakeProcProbeAcceptsOnlyTheLauncherAndItsRegisteredDescendants()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-process-isolation");
        Path proc = Files.createDirectory(temporaryDirectory.resolve("proc-clean"));
        writeProcess(proc, 4100, 1, 1000, 100L);
        writeProcess(proc, 4101, 4100, 1000, 101L);

        Result startup = run(
            binary, "--process-isolation-offline-probe-v1",
            proc.toString(), "1000", "4100", "100", "STARTUP"
        );
        assertThat(startup.exitCode()).isNotZero();

        Result execution = run(
            binary, "--process-isolation-offline-probe-v1",
            proc.toString(), "1000", "4100", "100", "EXECUTION"
        );
        assertThat(execution.exitCode()).isZero();
        assertThat(execution.output())
            .contains("BIM_LW2_E1_PROCESS_ISOLATION_PROBE_PASS")
            .contains("phase=EXECUTION")
            .contains("count=2")
            .containsPattern("sha256=[0-9a-f]{64}");
    }

    @Test
    void fakeProcProbeTracksSubordinateUidDescendantsAcrossDoubleForkAncestry()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-process-subuid");
        Path proc = Files.createDirectory(
            temporaryDirectory.resolve("proc-subuid")
        );
        writeProcess(proc, 4150, 1, 1000, 150L);
        writeProcess(proc, 4151, 4150, 100000, 151L);
        writeProcess(proc, 4152, 4151, 100000, 152L);

        Result execution = run(
            binary, "--process-isolation-offline-probe-v1",
            proc.toString(), "1000", "4150", "150", "EXECUTION"
        );

        assertThat(execution.exitCode()).as(execution.output()).isZero();
        assertThat(execution.output())
            .contains("BIM_LW2_E1_PROCESS_ISOLATION_PROBE_PASS")
            .contains("phase=EXECUTION")
            .contains("count=3");

        Result quiesce = run(
            binary, "--process-isolation-offline-probe-v1",
            proc.toString(), "1000", "4150", "150", "QUIESCE"
        );
        assertThat(quiesce.exitCode()).as(quiesce.output()).isZero();
        assertThat(quiesce.output())
            .contains("phase=QUIESCE")
            .contains("count=3");
    }

    @Test
    void subordinateUidDescendantPidReuseIsRejectedByStartTime()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-process-subuid-reuse");
        Path firstScan = Files.createDirectory(
            temporaryDirectory.resolve("proc-subuid-first")
        );
        Path secondScan = Files.createDirectory(
            temporaryDirectory.resolve("proc-subuid-reused")
        );
        writeProcess(firstScan, 4170, 1, 1000, 170L);
        writeProcess(firstScan, 4171, 4170, 100000, 171L);
        writeProcess(secondScan, 4170, 1, 1000, 170L);
        writeProcess(secondScan, 4171, 4170, 100000, 172L);

        Result result = run(
            binary, "--process-isolation-offline-probe-v1",
            firstScan.toString(), "1000", "4170", "170", "EXECUTION",
            secondScan.toString()
        );

        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("rescan fixture");
    }

    @Test
    void fakeProcProbeIgnoresUnrelatedProcessesWithAnotherUid()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-process-unrelated-subuid");
        Path proc = Files.createDirectory(
            temporaryDirectory.resolve("proc-unrelated-subuid")
        );
        writeProcess(proc, 4190, 1, 1000, 190L);
        writeProcess(proc, 4191, 1, 100000, 191L);

        Result result = run(
            binary, "--process-isolation-offline-probe-v1",
            proc.toString(), "1000", "4190", "190", "EXECUTION"
        );

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("count=1");
    }

    @Test
    void fakeProcProbeRejectsAnUnrelatedSameUidSibling() throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-process-sibling");
        Path proc = Files.createDirectory(
            temporaryDirectory.resolve("proc-sibling")
        );
        writeProcess(proc, 4200, 1, 1000, 200L);
        writeProcess(proc, 4201, 1, 1000, 201L);

        Result execution = run(
            binary, "--process-isolation-offline-probe-v1",
            proc.toString(), "1000", "4200", "200", "EXECUTION"
        );
        Result quiesce = run(
            binary, "--process-isolation-offline-probe-v1",
            proc.toString(), "1000", "4200", "200", "QUIESCE"
        );

        assertThat(execution.exitCode()).isNotZero();
        assertThat(execution.output()).contains("refused the fixture");
        assertThat(quiesce.exitCode()).isNotZero();
        assertThat(quiesce.output()).contains("refused the fixture");
    }

    @Test
    void fakeProcProbeRejectsMalformedOrSymlinkedProcessRecords()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-process-malformed");
        Path malformed = Files.createDirectory(
            temporaryDirectory.resolve("proc-malformed")
        );
        writeProcess(malformed, 4300, 1, 1000, 300L);
        Files.writeString(
            malformed.resolve("4300/status"),
            "Name:\tfixture\nPPid:\t1\nUid:\tnot-a-number\n",
            StandardCharsets.UTF_8
        );
        Result malformedResult = run(
            binary, "--process-isolation-offline-probe-v1",
            malformed.toString(), "1000", "4300", "300", "STARTUP"
        );
        assertThat(malformedResult.exitCode()).isNotZero();

        Path symlinked = Files.createDirectory(
            temporaryDirectory.resolve("proc-symlink")
        );
        Path target = Files.createDirectory(
            temporaryDirectory.resolve("proc-symlink-target")
        );
        writeProcess(target, 4301, 1, 1000, 301L);
        Files.createSymbolicLink(
            symlinked.resolve("4301"), target.resolve("4301")
        );
        Result symlinkResult = run(
            binary, "--process-isolation-offline-probe-v1",
            symlinked.toString(), "1000", "4301", "301", "STARTUP"
        );
        assertThat(symlinkResult.exitCode()).isNotZero();
    }

    @Test
    void fakeProcProbeRejectsLauncherPidReuseAndLingeringDescendants()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-process-reuse");
        Path reused = Files.createDirectory(
            temporaryDirectory.resolve("proc-reused")
        );
        writeProcess(reused, 4400, 1, 1000, 401L);
        Result reusedResult = run(
            binary, "--process-isolation-offline-probe-v1",
            reused.toString(), "1000", "4400", "400", "STARTUP"
        );
        assertThat(reusedResult.exitCode()).isNotZero();

        Path firstScan = Files.createDirectory(
            temporaryDirectory.resolve("proc-child-first")
        );
        Path secondScan = Files.createDirectory(
            temporaryDirectory.resolve("proc-child-reused")
        );
        writeProcess(firstScan, 4450, 1, 1000, 450L);
        writeProcess(firstScan, 4451, 4450, 1000, 451L);
        writeProcess(secondScan, 4450, 1, 1000, 450L);
        writeProcess(secondScan, 4451, 4450, 1000, 452L);
        Result childReuse = run(
            binary, "--process-isolation-offline-probe-v1",
            firstScan.toString(), "1000", "4450", "450", "EXECUTION",
            secondScan.toString()
        );
        assertThat(childReuse.exitCode()).isNotZero();
        assertThat(childReuse.output()).contains("rescan fixture");

        Path lingering = Files.createDirectory(
            temporaryDirectory.resolve("proc-lingering")
        );
        writeProcess(lingering, 4500, 1, 1000, 500L);
        writeProcess(lingering, 4501, 4500, 1000, 501L);
        Result lingeringResult = run(
            binary, "--process-isolation-offline-probe-v1",
            lingering.toString(), "1000", "4500", "500", "POST_CLEANUP"
        );
        assertThat(lingeringResult.exitCode()).isNotZero();
    }

    @Test
    void exactPidfdQuiescenceKillsAndReapsADetachedSetsidDescendant()
        throws Exception {
        String source = Files.readString(SOURCE);
        assertThat(source)
            .contains("--worker-quiescence-self-test-v1")
            .contains("setsid()")
            .contains("pidfd_open")
            .contains("pidfd_send_signal")
            .contains("BIM_LW2_E1_WORKER_QUIESCENCE_SELF_TEST_PASS");

        if (!System.getProperty("os.name").toLowerCase(Locale.ROOT)
                .contains("linux")) {
            return;
        }
        Path binary = buildLauncher("bim-lw2-e1-worker-quiescence");
        Result result = run(binary, "--worker-quiescence-self-test-v1");
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).isEqualTo(
            "BIM_LW2_E1_WORKER_QUIESCENCE_SELF_TEST_PASS "
                + "setsidDescendant=terminated reaped=true\n"
        );
    }

    @Test
    void detachedDescendantCannotKeepTheResultPipeOpenForever()
        throws Exception {
        String source = Files.readString(SOURCE);
        String wait = source.substring(
            source.indexOf("static bool wait_for_process_guarded_child("),
            source.indexOf("static int run_launch(")
        );

        assertThat(wait)
            .contains("post_exit_drain_rounds")
            .contains("E1_RESULT_PIPE_POST_EXIT_ROUNDS")
            .contains("if (child_exited && !pipe_closed")
            .contains("break;");
    }

    @Test
    void terminationSignalForcesTheDirectChildIntoBoundedKillAndQuiesce()
        throws Exception {
        String source = Files.readString(SOURCE);
        String wait = source.substring(
            source.indexOf("static bool wait_for_process_guarded_child("),
            source.indexOf("static int run_launch(")
        );

        assertThat(wait)
            .contains("if (termination_signal != 0) guard_valid = false;")
            .contains("E1_GUARD_FAILURE_ROUNDS")
            .contains("kill(-child, SIGKILL)")
            .contains("kill(child, SIGKILL)")
            .doesNotContain("waitpid(child, &child_status, 0)");
    }

    @Test
    void trustedHelperRemainsCollisionSafeWhenStandardStreamsAreClosed()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-helper-fd-collision");

        Result result = run(binary, "--trusted-helper-fd-self-test");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).isEqualTo(
            "BIM_LW2_E1_TRUSTED_HELPER_FD_SELF_TEST_PASS\n"
        );
    }

    @Test
    void downstreamExecutablesReceiveOnlyTheirPurposeDescriptors()
        throws Exception {
        Path binary = buildLauncher("bim-lw2-e1-purpose-fd-isolation");

        Result result = run(binary, "--purpose-fd-isolation-self-test");

        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).isEqualTo(
            "BIM_LW2_E1_PURPOSE_FD_ISOLATION_SELF_TEST_PASS "
                + "exporter=0,1,2,7,9,14 canary=0,1,2,7,10,12,14\n"
        );
    }

    @Test
    void macOsAclProbeAcceptsNoAclAndRejectsAnExtendedAcl() throws Exception {
        if (!System.getProperty("os.name").toLowerCase(Locale.ROOT)
                .contains("mac")) {
            return;
        }
        Path binary = temporaryDirectory.resolve("bim-lw2-e1-acl-probe");
        Process build = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            binary.toString()
        ).redirectErrorStream(true).start();
        assertThat(build.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(build.exitValue()).isZero();

        Path fixture = temporaryDirectory.resolve("acl-fixture");
        Files.writeString(fixture, "fixture", StandardCharsets.UTF_8);
        Process clearAcl = new ProcessBuilder(
            "/bin/chmod", "-N", fixture.toString()
        ).redirectErrorStream(true).start();
        assertThat(clearAcl.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(clearAcl.exitValue()).isZero();
        Result clear = run(binary, "--acl-state-v1", fixture.toString());
        assertThat(clear.exitCode()).isZero();
        assertThat(clear.output()).isEqualTo("CLEAR\n");

        String user = System.getProperty("user.name");
        Process addAcl = new ProcessBuilder(
            "/bin/chmod", "+a", "user:" + user + " allow read",
            fixture.toString()
        ).redirectErrorStream(true).start();
        assertThat(addAcl.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(addAcl.exitValue()).isZero();
        Result extended = run(binary, "--acl-state-v1", fixture.toString());
        assertThat(extended.exitCode()).isEqualTo(3);
        assertThat(extended.output()).isEqualTo("EXTENDED\n");
    }

    @Test
    void compilerEnvironmentPollutionCannotChangeBuildOutput()
        throws Exception {
        String buildSource = Files.readString(BUILD);
        assertThat(buildSource)
            .contains("/usr/bin/mktemp -d /tmp/")
            .contains("${EUID}:700")
            .contains("/usr/bin/env -i")
            .contains("PATH=\"${FIXED_PATH}\"")
            .contains("TMPDIR=\"${COMPILER_TMPDIR}\"")
            .contains("/usr/bin/clang")
            .doesNotContain("${TMPDIR:-/tmp}")
            .doesNotContain("CLANG_TMPDIR");

        Path attackerWritableTmp = Files.createDirectory(
            temporaryDirectory.resolve("attacker-writable-compiler-tmp")
        );
        Files.setPosixFilePermissions(
            attackerWritableTmp,
            PosixFilePermissions.fromString("rwxrwxrwx")
        );
        Path missingCallerTmp = temporaryDirectory.resolve(
            "missing-caller-compiler-tmp"
        );
        Path cleanLauncher = temporaryDirectory.resolve("clean-launcher");
        Path pollutedLauncher = temporaryDirectory.resolve(
            "polluted-launcher"
        );

        Result clean = build(
            cleanLauncher, attackerWritableTmp, java.util.Map.of()
        );
        Result polluted = build(
            pollutedLauncher, missingCallerTmp, compilerPollution()
        );

        assertThat(clean.exitCode()).as(clean.output()).isZero();
        assertThat(polluted.exitCode()).as(polluted.output()).isZero();
        assertThat(clean.output()).isEmpty();
        assertThat(polluted.output()).isEqualTo(clean.output());
        assertThat(cleanLauncher).isExecutable();
        assertThat(pollutedLauncher).isExecutable();
        Result cleanProbe = run(cleanLauncher, "--launch-v1");
        Result pollutedProbe = run(pollutedLauncher, "--launch-v1");
        assertThat(cleanProbe.exitCode()).isNotZero();
        assertThat(pollutedProbe.exitCode()).isEqualTo(cleanProbe.exitCode());
        assertThat(pollutedProbe.output()).isEqualTo(cleanProbe.output());
        try (var entries = Files.list(attackerWritableTmp)) {
            assertThat(entries).isEmpty();
        }
        assertThat(missingCallerTmp).doesNotExist();
    }

    private static java.util.Map<String, String> compilerPollution() {
        String missing = "/definitely/missing/bim-lw2-e1-compiler-pollution";
        return java.util.Map.of(
            "CPATH", missing,
            "C_INCLUDE_PATH", missing,
            "CPLUS_INCLUDE_PATH", missing,
            "OBJC_INCLUDE_PATH", missing,
            "LIBRARY_PATH", missing,
            "SDKROOT", missing,
            "CCC_OVERRIDE_OPTIONS", "+-DBIM_LW2_E1_ENV_POLLUTED=1",
            "MACOSX_DEPLOYMENT_TARGET", "99.0"
        );
    }

    private static Result build(
        Path output,
        Path compilerTmp,
        java.util.Map<String, String> additions
    ) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            output.toString()
        ).redirectErrorStream(true);
        java.util.Map<String, String> environment = builder.environment();
        compilerPollution().keySet().forEach(environment::remove);
        environment.put("TMPDIR", compilerTmp.toString());
        environment.putAll(additions);
        Process process = builder.start();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        return new Result(
            process.exitValue(),
            new String(
                process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
            )
        );
    }

    private static Result run(Path executable, String... arguments)
        throws Exception {
        String[] command = new String[arguments.length + 1];
        command[0] = executable.toString();
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        Process process = new ProcessBuilder(command)
            .redirectErrorStream(true)
            .start();
        assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue();
        return new Result(
            process.exitValue(),
            new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
        );
    }

    private Path buildLauncher(String name) throws Exception {
        Path binary = temporaryDirectory.resolve(name);
        Process build = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            binary.toString()
        ).redirectErrorStream(true).start();
        assertThat(build.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(new String(
            build.getInputStream().readAllBytes(), StandardCharsets.UTF_8
        )).isEmpty();
        assertThat(build.exitValue()).isZero();
        return binary;
    }

    private Result buildWithWorkerIdentity(
        Path output,
        String home,
        String shell
    ) throws Exception {
        Process process = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            output.toString(),
            "UNCONFIGURED", "UNCONFIGURED", "UNCONFIGURED",
            "UNCONFIGURED", "UNCONFIGURED", "UNCONFIGURED",
            "UNCONFIGURED", "UNCONFIGURED", "UNCONFIGURED",
            "UNCONFIGURED", "UNCONFIGURED", "UNCONFIGURED",
            "/private/var/db/zhuoyu/acceptance/bim-lw2-e1-formal-state",
            "0", "bimlw2e1", "62001", "62001", home, shell
        ).redirectErrorStream(true).start();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        return new Result(
            process.exitValue(),
            new String(
                process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
            )
        );
    }

    private static void writeProcess(
        Path proc,
        int pid,
        int parentPid,
        int uid,
        long startTime
    ) throws Exception {
        Path process = Files.createDirectory(proc.resolve(Integer.toString(pid)));
        Files.writeString(
            process.resolve("status"),
            "Name:\tfixture\nPPid:\t" + parentPid + "\nUid:\t"
                + uid + "\t" + uid + "\t" + uid + "\t" + uid + "\n",
            StandardCharsets.UTF_8
        );
        StringBuilder stat = new StringBuilder()
            .append(pid).append(" (fixture) S");
        for (int field = 4; field <= 22; field++) {
            long value = field == 4 ? parentPid
                : (field == 22 ? startTime : 0L);
            stat.append(' ').append(value);
        }
        stat.append(" 0\n");
        Files.writeString(
            process.resolve("stat"), stat.toString(), StandardCharsets.UTF_8
        );
    }

    private record Result(int exitCode, String output) {}
}
