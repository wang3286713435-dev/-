package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MainDirectoryV82BuildManifestScriptContractTest {

    private static final Path GENERATOR = Path.of(
        "../../scripts/dev/create-main-directory-v82-build-manifest.sh"
    ).normalize();
    private static final Path HTTP_GATE = Path.of(
        "../../scripts/dev/check-main-directory-v82-http-isolated.sh"
    ).normalize();
    private static final Path WRAPPER_PROPERTIES = Path.of(
        "../../backend/.mvn/wrapper/maven-wrapper.properties"
    ).normalize();

    @Test
    void generatorBuildsAndBindsOneCleanExactCandidate() throws Exception {
        String source = source(GENERATOR);

        assertThat(source)
            .contains("-DskipTests=false -Dmaven.test.skip=false -DskipITs=false clean package")
            .doesNotContain("-DskipTests=true")
            .doesNotContain("-Dmaven.test.skip=true")
            .doesNotContain("mavenResult=${")
            .contains("status --porcelain=v1 --untracked-files=all")
            .contains("rev-parse HEAD")
            .contains("delivery-app-1.0.0-SNAPSHOT.jar")
            .contains("V82__legacy_directory_projection.sql")
            .contains("MAIN_DIRECTORY_V82_BUILD_V2")
            .contains("sourceSha256", "jarSha256", "migrationSha256")
            .contains("jarMigrationSha256")
            .contains("\"mavenResult\": \"PASS\"")
            .contains("testSummary", "testReportsSha256")
            .contains("requiredGateSuites")
            .contains("javaBinRealpath", "javaBinSha256", "javaVersion")
            .contains("mavenWrapperSha256", "mavenWrapperPropertiesSha256")
            .contains("mavenVersion", "mavenJavaVersion")
            .contains("generatorSha256", "generatorContractSha256")
            .contains("tests, passed, failures, errors, skipped")
            .contains("O_EXCL", "O_NOFOLLOW", "os.link")
            .doesNotContain("os.replace(temp, output)")
            .contains("os.fchmod(descriptor, 0o600)")
            .contains("env -i")
            .contains("-DskipTests=false", "-Dmaven.test.skip=false", "-DskipITs=false")
            .contains("MAVEN_OPTS", "MAVEN_ARGS", "MAVEN_CONFIG")
            .contains("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")
            .contains("target/surefire-reports", "target/failsafe-reports")
            .contains("MainDirectoryV82BuildManifestScriptContractTest")
            .contains("MainDirectoryV82HttpScriptContractTest")
            .contains("MainDirectoryV82IsolatedScriptContractTest")
            .contains("MainDirectoryV82CandidateWorkerIsolationConfigurationTest")
            .contains("CandidateDirectoryWorkerProfileTest")
            .contains("MessageNotificationDeliveryWorkerProfileTest")
            .contains("BlenderConversionWorkerProfileTest")
            .contains("AssetNasScanPatrolWorkerTest")
            .contains("required_gate_suites", "repositoryPolicy")
            .contains("--self-test")
            .contains("--run");
    }

    @Test
    void buildUsesPrivateMavenStateAndPinsTheSupportedToolchain() throws Exception {
        String generator = source(GENERATOR);
        String runBuild = function(generator, "run_build()", "case \"${MODE}\"");

        assertThat(generator)
            .contains("REQUIRED_JAVA_MAJOR=\"21\"")
            .contains("REQUIRED_MAVEN_VERSION=\"3.9.9\"");
        assertThat(runBuild)
            .contains("mktemp -d")
            .contains("chmod 700")
            .contains("HOME=\"${build_home}\"")
            .contains("MAVEN_USER_HOME=\"${maven_user_home}\"")
            .contains("-Dmaven.repo.local=\"${maven_repository}\"")
            .contains("-Duser.home=\"${build_home}\"")
            .contains("--settings \"${maven_settings}\"")
            .contains("--toolchains \"${maven_toolchains}\"")
            .contains("\"${java_realpath}\" -version")
            .contains("-Duser.home=\"${build_home}\" --version)")
            .contains("maven_version=\"$(printf")
            .contains("maven_java_version=\"$(printf")
            .contains("\"${maven_version}\" == \"${REQUIRED_MAVEN_VERSION}\"")
            .contains("\"${maven_java_version}\" =~ ^${REQUIRED_JAVA_MAJOR}")
            .contains("MAVEN_SKIP_RC=true")
            .contains("repository_policy=\"PRIVATE_EPHEMERAL\"")
            .contains("repositoryPolicy=%s")
            .contains("java_realpath", "java_sha", "java_version")
            .contains("mvnw_sha", "wrapper_properties_sha")
            .contains("generator_sha", "generator_contract_sha")
            .contains("trap cleanup_build_home EXIT")
            .doesNotContain("SAFE_BUILD_HOME")
            .doesNotContain("${HOME:-/tmp}")
            .doesNotContain("$HOME/.m2")
            .doesNotContain("${HOME}/.m2");
    }

    @Test
    void wrapperDistributionAndEveryBuildInputAreCryptographicallyBound() throws Exception {
        String generator = source(GENERATOR);
        String wrapper = source(WRAPPER_PROPERTIES);

        assertThat(wrapper).contains(
            "distributionSha256Sum=4ec3f26fb1a692473aea0235c300bd20f0f9fe741947c82c1234cefd76ac3a3c"
        );
        assertThat(generator)
            .contains("MAVEN_WRAPPER=", "MAVEN_WRAPPER_PROPERTIES=")
            .contains("GENERATOR_FILE=", "GENERATOR_CONTRACT_FILE=")
            .contains("os.path.realpath")
            .contains("shasum -a 256")
            .contains("distributionSha256Sum")
            .contains("REQUIRED_MAVEN_DISTRIBUTION_SHA256")
            .contains("generatorSha256", "generatorContractSha256")
            .contains("mavenWrapperSha256", "mavenWrapperPropertiesSha256");
    }

    @Test
    void runRequiresOneExplicitPrivateOutputDirectoryOutsideTheRepository() throws Exception {
        String generator = source(GENERATOR);
        String runBuild = function(generator, "run_build()", "case \"${MODE}\"");

        assertThat(generator)
            .contains("OUTPUT=\"${MAIN_DIRECTORY_V82_BUILD_MANIFEST_OUTPUT:-}\"")
            .doesNotContain("${APP_JAR}.build-manifest.json");
        assertThat(runBuild)
            .contains("validate_output_destination")
            .doesNotContain("mkdir -p");
        assertThat(function(
            generator,
            "validate_output_destination()",
            "write_manifest()"
        )).contains("current user", "group/world", "outside the repository")
            .contains("output parent must be empty");
    }

    @Test
    void buildComparesJarMigrationBytesAndRecordsBothDigests() throws Exception {
        String runBuild = function(
            source(GENERATOR),
            "run_build()",
            "case \"${MODE}\""
        );

        assertThat(runBuild)
            .contains("BOOT-INF/classes/db/migration/V82__legacy_directory_projection.sql")
            .contains("source_migration")
            .contains("jar_migration")
            .contains("jar_migration == source_migration")
            .contains("jar_migration_sha")
            .contains("migration_sha")
            .contains("${jar_migration_sha}\" == \"${migration_sha}");
    }

    @Test
    void everyRequiredGateSuiteMustHaveItsOwnPassingXmlReport() throws Exception {
        String summary = function(
            source(GENERATOR),
            "test_report_summary()",
            "self_test()"
        );

        assertThat(summary)
            .contains("required_gate_suites")
            .contains("MainDirectoryV82BuildManifestScriptContractTest")
            .contains("MainDirectoryV82HttpScriptContractTest")
            .contains("MainDirectoryV82IsolatedScriptContractTest")
            .contains("MainDirectoryV82CandidateWorkerIsolationConfigurationTest")
            .contains("CandidateDirectoryWorkerProfileTest")
            .contains("MessageNotificationDeliveryWorkerProfileTest")
            .contains("BlenderConversionWorkerProfileTest")
            .contains("AssetNasScanPatrolWorkerTest")
            .contains("if name not in suites")
            .contains("gate_tests <= 0")
            .contains("gate_failures != 0")
            .contains("gate_errors != 0")
            .contains("gate_passed <= 0")
            .contains("gate_skipped >= gate_tests");
    }

    @Test
    void surefireReportsAreReadOnceThroughOneVerifiedNoFollowDescriptor() throws Exception {
        String summary = function(
            source(GENERATOR),
            "test_report_summary()",
            "self_test()"
        );

        assertThat(summary)
            .contains("os.O_RDONLY", "os.O_NOFOLLOW", "os.open")
            .contains("os.fstat", "stat.S_ISREG", "st_uid", "stat.S_IMODE")
            .contains("ET.fromstring(content)")
            .doesNotContain("report.read_bytes()")
            .doesNotContain("ET.parse(report)");
    }

    @Test
    void manifestPayloadIsVerifiedThroughTheOriginalReadWriteDescriptor() throws Exception {
        String writer = function(
            source(GENERATOR),
            "write_manifest()",
            "test_report_summary()"
        );

        assertThat(writer)
            .contains("os.O_RDWR", "os.lseek", "os.read", "json.loads")
            .contains("os.fstat")
            .doesNotContain("with open(temp")
            .doesNotContain("json.load(handle)");
    }

    @Test
    void publicationIsAnchoredToOneFrozenPrivateParentDirectoryDescriptor() throws Exception {
        String writer = function(
            source(GENERATOR),
            "write_manifest()",
            "test_report_summary()"
        );

        assertThat(writer)
            .contains("os.O_DIRECTORY", "parent_descriptor", "frozen_parent")
            .contains("stat.S_ISDIR", "st_uid", "stat.S_IMODE")
            .contains("dir_fd=parent_descriptor")
            .contains("src_dir_fd=parent_descriptor")
            .contains("dst_dir_fd=parent_descriptor")
            .contains("os.fsync(parent_descriptor)")
            .doesNotContain("os.link(temp, output")
            .doesNotContain("temp.unlink()")
            .doesNotContain("output.unlink()");
    }

    @Test
    void parentIdentityApprovedBeforeTheBuildIsRequiredAtPublication() throws Exception {
        String generator = source(GENERATOR);
        String runBuild = function(generator, "run_build()", "case \"${MODE}\"");
        String writer = function(generator, "write_manifest()", "test_report_summary()");

        assertThat(runBuild)
            .contains("output_parent_fingerprint=\"$(validate_output_destination")
            .contains("${output_parent_fingerprint}");
        assertThat(writer)
            .contains("EXPECTED_PARENT_FINGERPRINT_VALUE")
            .contains("frozen_parent.st_dev", "frozen_parent.st_ino")
            .contains("stat.S_IMODE(frozen_parent.st_mode)");
    }

    @Test
    void generatorAndHttpGateUseTheSameBackendSourceDigest() throws Exception {
        String generator = source(GENERATOR);
        String httpGate = source(HTTP_GATE);

        assertThat(function(generator, "source_tree_sha256()", "file_sha256()"))
            .isEqualTo(function(httpGate, "source_tree_sha256()", "file_sha256()"));
        assertThat(generator)
            .contains("BOOT-INF/classes/db/migration/V82__legacy_directory_projection.sql");
        assertThat(httpGate)
            .contains("BOOT-INF/classes/db/migration/V82__legacy_directory_projection.sql")
            .contains("MIGRATION_TO_CHECK")
            .contains("migration == source_migration")
            .doesNotContain("archive.read(\"db/migration/V82__legacy_directory_projection.sql\")");
    }

    @Test
    void selfTestDoesNotInvokeMavenOrWriteTheRepository() throws Exception {
        String selfTest = function(source(GENERATOR), "self_test()", "run_build()");

        assertThat(selfTest)
            .doesNotContain("./mvnw")
            .doesNotContain("git add")
            .doesNotContain("git commit")
            .contains("mktemp -d", "write_manifest")
            .contains("test_report_summary \"${report_root}\"")
            .contains("required gate suite omission was not rejected")
            .contains("private output parent rejection failed")
            .contains("output overwrite was not rejected")
            .contains("symlink output was not rejected")
            .contains("symlink report was not rejected")
            .contains("insecure report mode was not rejected")
            .contains("replaced output parent was not rejected")
            .contains("concurrent no-clobber publication did not select one winner");
    }

    private static String source(Path path) throws Exception {
        assertThat(path).exists();
        return Files.readString(path);
    }

    private static String function(String source, String start, String end) {
        int startIndex = source.indexOf(start);
        int endIndex = source.indexOf(end, startIndex);
        assertThat(startIndex).isGreaterThanOrEqualTo(0);
        assertThat(endIndex).isGreaterThan(startIndex);
        return source.substring(startIndex, endIndex);
    }
}
