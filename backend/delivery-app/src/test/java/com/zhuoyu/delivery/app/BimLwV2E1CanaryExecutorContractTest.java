package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimLwV2E1CanaryExecutorContractTest {

    private static final Path SOURCE = Path.of(
        "../../scripts/dev/native/bim-lw2-e1-canary-executor.c"
    ).normalize();
    private static final Path BUILD = Path.of(
        "../../scripts/dev/build-bim-lw2-e1-canary-executor.sh"
    ).normalize();

    @TempDir
    Path temporaryDirectory;

    @Test
    void executorConsumesOnlyTheExactTwoIfcPurposeAndBindsEveryIdentity()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("BIM_LW2_E1_PURPOSE_CAPABILITY_V1")
            .contains("RUN_TWO_IFC_CANARY")
            .contains("E1_TWO_IFC_REGENERATION")
            .contains("\\\"projectId\\\":505")
            .contains("\\\"sourceFileIds\\\":[18497,18498]")
            .contains("\\\"sourceObjectVersionIds\\\":[11458,11459]")
            .contains("E1_CANARY_CAPABILITY_FD")
            .contains("E1_LAUNCH_RECEIPT_FD")
            .contains("E1_CANARY_SCRIPT_FD")
            .contains("E1_RUN_ROOT_FD")
            .contains("resolve_running_executable")
            .contains("bind_path(self_path, 0, 0555, &executor)")
            .contains("canaryExecutor")
            .contains("prebuiltTestRunner")
            .contains("rootlessRuntime")
            .contains("canaryScript")
            .contains("BIM_LW2_E1_CANARY_CONSUMPTION_RECEIPT_V1")
            .contains("BIM_LW2_E1_ARTIFACT_RECEIPT_V1")
            .contains("artifact-package.receipt.json")
            .contains("\\\"status\\\":\\\"ARTIFACTS_VERIFIED\\\"")
            .contains("\\\"artifactCount\\\":9")
            .contains("component-index.json")
            .contains("manifest.json")
            .contains("model-metadata.json")
            .contains("model.frag")
            .contains("preview.png")
            .contains("properties.json")
            .contains("quality-report.json")
            .contains("relations.json")
            .contains("thumbnail.png")
            .contains("publish_artifact_receipt(")
            .contains("O_CREAT | O_EXCL | O_NOFOLLOW")
            .contains("fsync(receipt_fd)")
            .contains("fsync(E1_RUN_ROOT_FD)")
            .doesNotContain("getenv(")
            .doesNotContain("system(")
            .doesNotContain("popen(")
            .doesNotContain("/bin/sh");

        assertThat(source.lastIndexOf("publish_artifact_receipt("))
            .isGreaterThan(source.lastIndexOf("two-IFC canary failed"));
        assertThat(source)
            .contains("bind_path(path, owner, 0400, &identity)")
            .doesNotContain("bind_path(path, owner, 0600, &identity)");
    }

    @Test
    void executorClosesSensitiveDescriptorsAndUsesFixedCommandsAndEnvironment()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("close_sensitive_descriptors")
            .contains("close(E1_LAUNCH_RECEIPT_FD)")
            .contains("close(E1_CANARY_CAPABILITY_FD)")
            .contains("close(E1_RUN_ROOT_FD)")
            .contains("close_all_except")
            .contains("--downstream-fd-self-test")
            .contains("grantFdsInherited=false")
            .contains("--regenerate-two-ifc-v1")
            .contains("--execute-two-ifc-v1")
            .contains("/bin/bash")
            .contains("/dev/fd/3")
            .contains("PATH=/usr/bin:/bin:/usr/sbin:/sbin")
            .contains("JAVA_TOOL_OPTIONS")
            .contains("JDK_JAVA_OPTIONS")
            .contains("MAVEN_OPTS")
            .contains("prctl(PR_SET_NO_NEW_PRIVS")
            .contains("setuid(real_uid)")
            .contains("setgid(real_gid)")
            .contains("kill(-child_pid, signal_number)")
            .contains("setpgid(0, 0)")
            .doesNotContain("execvp(")
            .doesNotContain("execvpe(");
    }

    @Test
    void artifactHashingRechecksEveryFileAndItsContainingPackage()
        throws Exception {
        String source = Files.readString(SOURCE);

        assertThat(source)
            .contains("same_artifact_identity(")
            .contains("package_identity_is_stable(")
            .contains("package_has_exact_artifact_names(package_fd)")
            .contains("package_fd, \".\", O_RDONLY | O_DIRECTORY | O_NOFOLLOW")
            .doesNotContain("const int scan_fd = dup(package_fd)")
            .contains("open_package_directory(")
            .contains("run_root_fd, file_id, owner")
            .contains("before.st_ctime")
            .contains("current.st_ctime")
            .contains("before.st_mtime")
            .contains("current.st_mtime");
        assertThat(count(source, "package_has_exact_artifact_names(package_fd)"))
            .isGreaterThanOrEqualTo(2);
    }

    @Test
    void artifactDirectoriesFilesAndReceiptRejectExtendedAclsOnLinux()
        throws Exception {
        String source = Files.readString(SOURCE);
        String publication = source.substring(
            source.indexOf("static void publish_artifact_receipt("),
            source.indexOf("static void close_all_except(")
        );

        assertThat(source)
            .contains("#include <sys/acl.h>")
            .contains("#include <sys/xattr.h>")
            .contains("system.posix_acl_access")
            .contains("system.posix_acl_default")
            .contains("fgetxattr(descriptor")
            .contains("errno != ENODATA")
            .contains("extended_acl_fd_state(package_fd)")
            .contains("extended_acl_fd_state(descriptor)");
        assertThat(publication)
            .contains("extended_acl_fd_state(receipt_fd)")
            .contains("fstatat(run_root_fd, \"artifact-package.receipt.json\"");
    }

    @Test
    void strictBuildProducesAnOfflineSelfTestingBinary() throws Exception {
        String buildSource = Files.readString(BUILD);
        assertThat(buildSource)
            .contains("/usr/bin/clang")
            .contains("-std=c17")
            .contains("-Werror")
            .contains("-Wpedantic")
            .contains("-fstack-protector-strong")
            .contains("-Wl,-pie")
            .doesNotContain("command -v")
            .doesNotContain("eval ");

        Path binary = temporaryDirectory.resolve("bim-lw2-e1-canary-executor");
        Process build = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            binary.toString()
        ).redirectErrorStream(true).start();
        assertThat(build.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(new String(
            build.getInputStream().readAllBytes(), StandardCharsets.UTF_8
        )).isEmpty();
        assertThat(build.exitValue()).isZero();

        Process selfTest = new ProcessBuilder(binary.toString(), "--self-test")
            .redirectErrorStream(true)
            .start();
        assertThat(selfTest.waitFor(15, TimeUnit.SECONDS)).isTrue();
        String output = new String(
            selfTest.getInputStream().readAllBytes(), StandardCharsets.UTF_8
        );
        assertThat(selfTest.exitValue()).isZero();
        assertThat(output).isEqualTo(
            "BIM_LW2_E1_CANARY_EXECUTOR_SELF_TEST_PASS tests=6 "
                + "externalResourcesTouched=false\n"
        );

        Process descriptorSelfTest = new ProcessBuilder(
            binary.toString(), "--downstream-fd-self-test"
        )
            .redirectErrorStream(true)
            .start();
        assertThat(descriptorSelfTest.waitFor(15, TimeUnit.SECONDS)).isTrue();
        String descriptorOutput = new String(
            descriptorSelfTest.getInputStream().readAllBytes(),
            StandardCharsets.UTF_8
        );
        assertThat(descriptorSelfTest.exitValue()).isZero();
        assertThat(descriptorOutput).isEqualTo(
            "BIM_LW2_E1_CANARY_EXECUTOR_FD_SELF_TEST_PASS "
                + "downstreamFds=0,1,2 grantFdsInherited=false\n"
        );
    }

    @Test
    void compilerEnvironmentPollutionCannotChangeBuildOutput()
        throws Exception {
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
        Path cleanBinary = temporaryDirectory.resolve("clean-canary-executor");
        Path pollutedBinary = temporaryDirectory.resolve(
            "polluted-canary-executor"
        );

        BuildResult clean = build(
            cleanBinary, attackerWritableTmp, Map.of()
        );
        BuildResult polluted = build(
            pollutedBinary,
            missingCallerTmp,
            compilerPollution()
        );

        assertThat(clean.exitCode()).as(clean.output()).isZero();
        assertThat(polluted.exitCode()).as(polluted.output()).isZero();
        assertThat(clean.output()).isEmpty();
        assertThat(polluted.output()).isEqualTo(clean.output());
        assertThat(cleanBinary).isExecutable();
        assertThat(pollutedBinary).isExecutable();
        BuildResult cleanSelfTest = run(cleanBinary, "--self-test");
        BuildResult pollutedSelfTest = run(pollutedBinary, "--self-test");
        assertThat(cleanSelfTest.exitCode()).isZero();
        assertThat(pollutedSelfTest.exitCode()).isZero();
        assertThat(pollutedSelfTest.output()).isEqualTo(cleanSelfTest.output());
        try (var entries = Files.list(attackerWritableTmp)) {
            assertThat(entries).isEmpty();
        }
        assertThat(missingCallerTmp).doesNotExist();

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
    }

    private static Map<String, String> compilerPollution() {
        String missing = "/definitely/missing/bim-lw2-e1-compiler-pollution";
        return Map.of(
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

    private static int count(String source, String fragment) {
        int count = 0;
        int offset = 0;
        while ((offset = source.indexOf(fragment, offset)) >= 0) {
            count++;
            offset += fragment.length();
        }
        return count;
    }

    private static BuildResult build(
        Path output,
        Path compilerTmp,
        Map<String, String> additions
    ) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            output.toString()
        ).redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        compilerPollution().keySet().forEach(environment::remove);
        environment.put("TMPDIR", compilerTmp.toString());
        environment.putAll(additions);
        Process process = builder.start();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        return new BuildResult(
            process.exitValue(),
            new String(
                process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
            )
        );
    }

    private static BuildResult run(Path executable, String argument)
        throws Exception {
        Process process = new ProcessBuilder(
            executable.toString(), argument
        ).redirectErrorStream(true).start();
        assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue();
        return new BuildResult(
            process.exitValue(),
            new String(
                process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
            )
        );
    }

    private record BuildResult(int exitCode, String output) {}
}
