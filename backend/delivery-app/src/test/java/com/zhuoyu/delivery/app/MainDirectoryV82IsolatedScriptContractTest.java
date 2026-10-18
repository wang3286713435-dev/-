package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class MainDirectoryV82IsolatedScriptContractTest {

    private static final Path SCRIPT = Path.of(
        "../../scripts/dev/check-main-directory-v82-isolated.sh"
    ).normalize();
    private static final Path MYSQL_TEST = Path.of(
        "src/test/java/com/zhuoyu/delivery/app/"
            + "LegacyDirectoryProjectionV82MysqlIntegrationTest.java"
    );
    private static final Path FORMAL_HELPER = Path.of(
        "../../scripts/dev/main-directory-formal-readonly-fingerprint.sh"
    ).normalize();

    @Test
    void formalHelperV3CapturesAuditBoundaryPrefixAndStrictDeltaInOneSnapshot()
        throws Exception {
        String helper = Files.readString(FORMAL_HELPER);

        assertThat(helper)
            .contains("MAIN_DIRECTORY_FORMAL_READONLY_V3")
            .contains("FORMAL_READONLY_AUDIT_AFTER_ID")
            .contains("snapshot_sql <<'SQL'")
            .contains("__AUDIT_BOUNDARY__")
            .contains("snapshot_sql=\"${snapshot_sql/__AUDIT_BOUNDARY__/${requested_boundary}}\"")
            .contains("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
            .contains("auditMaxId")
            .contains("auditPrefixCount")
            .contains("auditPrefixSha256")
            .contains("auditDeltaCount")
            .contains("auditDeltaAllowedCount")
            .contains("auditDeltaUnexpectedCount")
            .contains("auditDeltaSha256")
            .contains("ALLOWED_MOBILE_REFRESH_ONLY")
            .contains("mobile.security.refresh")
            .contains("MOBILE_AUTH_ATTEMPT")
            .contains("JSON_LENGTH(details_json) = 1")
            .contains("JSON_CONTAINS_PATH(details_json, 'one', '$.outcome') = 1")
            .contains("BINARY JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.outcome'))")
            .contains("= BINARY 'SUCCESS'")
            .contains("project_id IS NULL")
            .contains("operator_id IS NULL")
            .contains("REGEXP_LIKE(target_id, '^[A-Za-z0-9_-]{16}$', 'c')")
            .contains("REGEXP_LIKE(trace_id, '^[0-9a-f]{32}$', 'c')")
            .doesNotContain("\"auditRows\"")
            .doesNotContain("\"targetId\"")
            .doesNotContain("\"traceId\"")
            .doesNotContain("\"detailsJson\"");
    }

    @Test
    void databaseGateAttributesOnlyBoundedRefreshAppendsAndKeepsFormalStateImmutable()
        throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("MAIN_DIRECTORY_FORMAL_READONLY_V3")
            .contains("FORMAL_READONLY_AUDIT_AFTER_ID")
            .contains("FORMAL_AUDIT_BEFORE_MAX_ID")
            .contains("validate_formal_transition")
            .contains("auditPrefixSha256")
            .contains("auditDeltaAllowedCount")
            .contains("auditDeltaUnexpectedCount")
            .contains("auditDeltaGapCount")
            .contains("auditAutoIncrement")
            .contains("minimum != before_db[\"auditAutoIncrement\"]")
            .contains("after_db[\"auditDeltaGapCount\"] != 0")
            .contains("after_db[\"auditAutoIncrement\"] != maximum + 1")
            .contains("ALLOWED_MOBILE_REFRESH_ONLY")
            .contains("PASS_WITH_ALLOWED_AUDIT_APPEND")
            .contains("formal_fingerprint \"${FORMAL_AUDIT_BEFORE_MAX_ID}\"")
            .doesNotContain("${FORMAL_AFTER} != ${FORMAL_BEFORE}")
            .doesNotContain("formal zero writes");

        String cleanup = source.substring(
            source.indexOf("cleanup()"),
            source.indexOf("self_test()")
        );
        assertThat(cleanup)
            .contains("validate_formal_transition")
            .contains("正式业务/Flyway/授权/运行态或审计增量归因不满足门禁")
            .doesNotContain("审计/业务聚合哨兵在隔离验收期间发生变化");
    }

    @Test
    void selfTestCoversAllowedAndFailClosedAuditTransitions() throws Exception {
        String source = Files.readString(SCRIPT);
        String selfTest = source.substring(source.indexOf("self_test()"));

        assertThat(selfTest)
            .contains("allowed audit append is accepted")
            .contains("unknown audit action is rejected")
            .contains("changed audit prefix is rejected")
            .contains("business row drift is rejected")
            .contains("new leading audit id gap is rejected")
            .contains("new internal audit id gap is rejected")
            .contains("new trailing audit id gap is rejected")
            .contains("zero-delta auto-increment drift is rejected")
            .contains("over-limit audit delta is rejected")
            .contains("malformed audit delta is rejected");
    }

    @Test
    void gateRequiresOwnedIsolationScaleAndFormalFingerprintGuards() throws Exception {
        assertThat(SCRIPT).exists();
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("--self-test")
            .contains("--files")
            .contains("5001")
            .contains("100000")
            .contains("com.zhuoyu.acceptance.run-id")
            .contains("state_matches_run")
            .contains("owned_container")
            .contains("owned_maven_container")
            .contains("container_state_for")
            .contains("recover_recorded_container_ids")
            .contains("bind_reviewed_gate_docker_bin")
            .contains("verify_reviewed_gate_docker_bin")
            .contains("FORMAL_READONLY_EXPECTED_DOCKER_HOST")
            .contains("bind_reviewed_docker_endpoint")
            .contains("verify_frozen_docker_endpoint")
            .contains("freeze_docker_daemon_id")
            .contains("verify_frozen_docker_daemon_id")
            .contains("run_reviewed_docker_raw")
            .contains("FORMAL_DOCKER_BIN_FINGERPRINT")
            .contains("st_dev", "st_ino", "st_size")
            .contains("st_mtime_ns", "st_ctime_ns", "st_uid")
            .contains("freeze_formal_container_id")
            .contains("verify_frozen_formal_container_id")
            .contains("DOCKER_HOST")
            .contains("formalDockerEndpoint")
            .contains("docker()")
            .contains("\"${FORMAL_DOCKER_BIN_REALPATH}\" \"$@\"")
            .contains("capture_container_diagnostics")
            .contains("formal_fingerprint")
            .contains("MAIN_DIRECTORY_V82_FRESH_URL")
            .contains("MAIN_DIRECTORY_V82_UPGRADE_URL")
            .contains("MAVEN_IMAGE")
            .contains("MAVEN_CONTAINER_PURPOSE")
            .contains("--network \"container:${RECORDED_CONTAINER_ID}\"")
            .contains("jdbc:mysql://127.0.0.1:3306/${FRESH_DB}")
            .contains("--log-bin-trust-function-creators=1")
            .contains("GRANT PROCESS ON *.*")
            .contains("-Dsurefire.failIfNoSpecifiedTests=false")
            .contains("-Dmaven.repo.local=/maven-repository")
            .contains("LegacyDirectoryProjectionV82MysqlIntegrationTest")
            .contains("value[\"tests\"] - value[\"skipped\"] <= 0")
            .contains("legacy[\"tests\"] - legacy[\"skipped\"]")
            .contains("contract[\"tests\"] - contract[\"skipped\"]");

        String cleanup = source.substring(
            source.indexOf("cleanup()"),
            source.indexOf("self_test()")
        );
        assertThat(cleanup)
            .contains("state_matches_run && owned_maven_container")
            .contains("state_matches_run && owned_container")
            .contains("maven_name_state")
            .contains("mysql_name_state")
            .contains("if [[ \"${exit_code}\" -ne 0 && \"${FAIL}\" -eq 0 ]]")
            .contains("fail \"隔离门禁在未记录阶段失败\"")
            .doesNotContain("if [[ \"${CONTAINER_STARTED}\"");

        assertThat(source)
            .doesNotContain("docker rm -f $(")
            .doesNotContain("docker system prune")
            .doesNotContain("MAIN_DIRECTORY_V82_DB_PORT")
            .doesNotContain("-p \"127.0.0.1:${DB_PORT}:3306\"")
            .doesNotContain("127.0.0.1::3306")
            .doesNotContain("DROP DATABASE delivery_platform;")
            .doesNotContain("127.0.0.1:8080/api/");
    }

    @Test
    void dockerLifecycleIsTriStateAndBoundToBothExactCidfiles() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("MYSQL_CONTAINER_ID_FILE", "MAVEN_CONTAINER_ID_FILE")
            .contains("RECORDED_CONTAINER_ID", "RECORDED_MAVEN_CONTAINER_ID")
            .contains("classify_container_inspect()", "container_state_for()")
            .contains("EXISTS", "ABSENT", "UNKNOWN")
            .contains("--cidfile \"${MYSQL_CONTAINER_ID_FILE}\"")
            .contains("--cidfile \"${MAVEN_CONTAINER_ID_FILE}\"")
            .contains("^[0-9a-f]{64}$")
            .contains("actual_container_id", "actual_maven_container_id")
            .contains("docker rm -f -- \"${RECORDED_CONTAINER_ID}\"")
            .contains("docker rm -f -- \"${RECORDED_MAVEN_CONTAINER_ID}\"")
            .contains("permission denied", "daemon unavailable")
            .contains("UNKNOWN")
            .doesNotContain("container_exists()")
            .doesNotContain("maven_container_exists()");

        String cleanup = source.substring(
            source.indexOf("cleanup()"),
            source.indexOf("self_test()")
        );
        assertThat(cleanup)
            .contains("state_matches_run")
            .contains("owned_container")
            .contains("owned_maven_container")
            .contains("container_state_for \"${CONTAINER}\"")
            .contains("container_state_for \"${RECORDED_CONTAINER_ID}\"")
            .contains("container_state_for \"${MAVEN_CONTAINER}\"")
            .contains("container_state_for \"${RECORDED_MAVEN_CONTAINER_ID}\"")
            .contains("!= \"ABSENT\"");
    }

    @Test
    void ownedContainerChecksCompareCommandOutputInsteadOfExecutingIt() throws Exception {
        String source = Files.readString(SCRIPT);
        String ownershipChecks = source.substring(
            source.indexOf("owned_maven_container()"),
            source.indexOf("secure_capture_file()")
        );

        assertThat(ownershipChecks)
            .contains("actual_id=\"$(actual_maven_container_id)\" || return 1")
            .contains("actual_id=\"$(actual_container_id)\" || return 1")
            .contains("actual_name=\"$(container_name")
            .contains("actual_run_label=\"$(container_label")
            .contains("actual_purpose_label=\"$(container_label")
            .contains("|| return 1")
            .doesNotContain("\n    && \"$(");
    }

    @Test
    void liveContainerGuardsExecuteOwnershipFunctionsOutsideDoubleBrackets()
        throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains(
                "container_state_for \"${RECORDED_CONTAINER_ID}\")\" == \"EXISTS\" ]] \\\n"
                    + "  && state_matches_run \\\n"
                    + "  && owned_container"
            )
            .contains(
                "container_state_for \"${RECORDED_MAVEN_CONTAINER_ID}\")\" == \"EXISTS\" ]] \\\n"
                    + "  && state_matches_run \\\n"
                    + "  && owned_maven_container"
            )
            .doesNotContain("&& state_matches_run && owned_container ]]")
            .doesNotContain("&& state_matches_run && owned_maven_container ]]");
    }

    @Test
    void unpublishedMysqlPortIsVerifiedThroughContainerMetadata() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("container_has_no_published_ports()")
            .contains(".HostConfig.PortBindings")
            .contains(".HostConfig.PublishAllPorts")
            .contains(".NetworkSettings.Ports")
            .contains("PUBLISH_ALL_PORTS_JSON")
            .contains("NETWORK_PORTS_JSON")
            .contains("container_has_no_published_ports \"${RECORDED_CONTAINER_ID}\"")
            .doesNotContain("docker port \"${RECORDED_CONTAINER_ID}\"");
    }

    @Test
    void readonlyWorkspaceUsesRunOwnedSnapshotWithWritableTargetMountpoints() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("set -euo pipefail\nset +x\numask 077")
            .contains("MAVEN_SOURCE_ROOT=\"\"")
            .contains("MAVEN_SOURCE_ROOT_DEVICE=\"\"")
            .contains("MAVEN_SOURCE_ROOT_INODE=\"\"")
            .contains("prepare_maven_source_snapshot")
            .contains(
                "git -C \"${ROOT_DIR}\" archive --format=tar \"${GIT_HEAD}\" \\\n"
                    + "      backend \\\n"
                    + "      scripts/dev/check-main-directory-v82-isolated.sh \\\n"
                    + "      scripts/dev/main-directory-formal-readonly-fingerprint.sh \\\n"
                    + "      | MAVEN_RUNTIME_DIR=\"${RUNTIME_DIR}\" python3 -I -c '")
            .contains("tarfile.open(fileobj=io.BytesIO(payload), mode=\"r:\")")
            .contains("os.fchdir(snapshot_fd)")
            .contains("member.issym() or member.islnk()")
            .contains("verify_maven_source_snapshot")
            .contains("== \"${FORMAL_READONLY_HELPER_SHA256}\"")
            .contains(
                "snapshot_symlink=\"$(find \"${MAVEN_SOURCE_ROOT}/backend\" \\\n"
                    + "    -type l -print -quit)\" || return 1")
            .contains(
                "pom_list=\"$(find \"${MAVEN_SOURCE_ROOT}/backend\" \\\n"
                    + "    -name pom.xml -type f -not -path '*/target/*' -print \\\n"
                    + "    | LC_ALL=C sort)\" || return 1")
            .contains("mkdir -m 700 -- \"${project_dir}/target\"")
            .contains("--mount \"type=bind,src=${MAVEN_SOURCE_ROOT},dst=/workspace,readonly\"")
            .contains("MAVEN_EXCHANGE_DIR=\"${RUNTIME_DIR}/maven-exchange\"")
            .contains("MAIN_DIRECTORY_V82_METRICS_FILE=/maven-exchange/query-metrics.json")
            .contains("--mount \"type=bind,src=${MAVEN_EXCHANGE_DIR},dst=/maven-exchange\"")
            .doesNotContain("type=bind,src=${RUNTIME_DIR},dst=${RUNTIME_DIR}")
            .doesNotContain("MAVEN_SOURCE_TARGET_PLACEHOLDERS")
            .doesNotContain("cleanup_maven_source_target_placeholders");

        assertThat(source).contains(
            "fail \"本轮 Maven 源码快照路径或关键内容发生漂移\"\n"
                + "    runtime_removal_safe=false\n"
                + "    exit_code=1"
        );
    }

    @Test
    void mavenUsesPrivateRepositoryReadOnlySourcesWritableTargetsAndHostUser() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("MAVEN_REPOSITORY_DIR")
            .contains("MAVEN_TARGET_ROOT")
            .contains("prepare_maven_writable_mounts")
            .contains("readonly")
            .contains("/workspace/${relative}/target")
            .contains("--user \"$(id -u):$(id -g)\"")
            .contains("-Dmaven.repo.local=/maven-repository")
            .contains("HOME=/maven-home")
            .doesNotContain("${HOME}/.m2:/root/.m2")
            .doesNotContain("${ROOT_DIR}:/workspace\"");
    }

    @Test
    void summaryIsAtomicallyPublishedWithoutOverwriteAndWriteFailureIsCounted() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("SUMMARY_TEMP_FILE")
            .contains("secure_capture_file")
            .contains("publish_summary_atomically")
            .contains("os.link")
            .contains("json.load")
            .contains("无法原子写入验收摘要")
            .contains("fail \"无法原子写入验收摘要\"");

        String summaryWriter = source.substring(
            source.indexOf("write_summary()"),
            source.indexOf("mysql_root()")
        );
        assertThat(summaryWriter)
            .contains("| secure_capture_file \"${SUMMARY_TEMP_FILE}\"")
            .doesNotContain(">\"${SUMMARY_TEMP_FILE}\"")
            .doesNotContain(">\"${SUMMARY_FILE}\"")
            .doesNotContain("os.replace");
    }

    @Test
    void allRetainedEvidenceUsesOneNoClobberDescriptorAndSafeFailureCleanup()
        throws Exception {
        String source = Files.readString(SCRIPT);
        String capture = source.substring(
            source.indexOf("secure_capture_file()"),
            source.indexOf("capture_container_diagnostics()")
        );

        assertThat(capture)
            .contains("os.O_EXCL")
            .contains("os.O_NOFOLLOW")
            .contains("sys.stdin.buffer.read")
            .contains("os.write(descriptor")
            .contains("os.fsync(descriptor)")
            .contains("os.fsync(parent_fd)")
            .contains("identity = (info.st_dev, info.st_ino)")
            .contains("(current.st_dev, current.st_ino) == identity")
            .contains("os.unlink(name, dir_fd=parent_fd)")
            .contains("SECURE_CAPTURE_TEST_FAIL_AFTER_BYTES");

        assertThat(source)
            .contains("| secure_capture_file \"${CONTAINER_DIAGNOSTICS_FILE}\"")
            .contains("| secure_capture_file \"${MYSQL_TAIL_FILE}\"")
            .contains("| secure_capture_file \"${MAVEN_LOG_FILE}\"")
            .contains("| secure_capture_file \"${SUMMARY_TEMP_FILE}\"")
            .contains("secure capture is no-clobber, refuses symlinks")
            .contains("failed secure capture left a partial file")
            .doesNotContain(">\"${CONTAINER_DIAGNOSTICS_FILE}\"")
            .doesNotContain(">\"${MYSQL_TAIL_FILE}\"")
            .doesNotContain(">\"${MAVEN_LOG_FILE}\"")
            .doesNotContain(">\"${SUMMARY_TEMP_FILE}\"");
    }

    @Test
    void formalTargetAndDockerExecutableAreIndependentlyPinnedAndRechecked() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("FORMAL_READONLY_EXPECTED_CONTAINER")
            .contains("FORMAL_READONLY_EXPECTED_DATABASE")
            .contains("FORMAL_READONLY_EXPECTED_DOCKER_BIN")
            .contains("FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256")
            .contains("FORMAL_DOCKER_BIN_REALPATH")
            .contains("FORMAL_DOCKER_BIN_SHA256")
            .contains("FORMAL_DOCKER_BIN_FINGERPRINT")
            .contains("freeze_formal_target")
            .contains("verify_frozen_formal_target")
            .contains("os.path.realpath")
            .contains("formalConfigContainer", "formalConfigDatabase", "dockerBinRealpath")
            .contains("dockerBinSha256");

        String daemonFreeze = source.substring(
            source.indexOf("freeze_docker_daemon_id()"),
            source.indexOf("# Every image, lifecycle")
        );
        assertThat(daemonFreeze)
            .contains("run_reviewed_docker_raw")
            .doesNotContain("$(docker info");

        String dockerWrapper = source.substring(
            source.indexOf("docker() {"),
            source.indexOf("freeze_formal_container_id()")
        );
        assertThat(dockerWrapper)
            .contains("verify_frozen_docker_daemon_id")
            .contains("run_reviewed_docker_raw \"$@\"");
        assertThat(countOccurrences(
            dockerWrapper,
            "verify_frozen_docker_daemon_id"
        )).isEqualTo(2);

        String cleanup = source.substring(
            source.indexOf("cleanup()"),
            source.indexOf("self_test()")
        );
        assertThat(cleanup)
            .contains("verify_frozen_formal_target")
            .contains("正式只读目标或 Docker 可执行文件发生漂移");
    }

    @Test
    void scaleRunRequiresCleanGitAndFreezesAllRelevantSourceDigests() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("require_clean_git")
            .contains("freeze_source_identity")
            .contains("verify_frozen_source_identity")
            .contains("GIT_HEAD")
            .contains("BACKEND_SOURCE_SHA256")
            .contains("GATE_SCRIPT_SHA256")
            .contains("LEGACY_TEST_SOURCE_SHA256")
            .contains("CONTRACT_TEST_SOURCE_SHA256")
            .contains("V82_MIGRATION_SHA256")
            .contains("gitHead", "backendSourceSha256", "gateScriptSha256")
            .contains("legacyTestSourceSha256", "contractTestSourceSha256")
            .contains("v82MigrationSha256");

        String cleanup = source.substring(
            source.indexOf("cleanup()"),
            source.indexOf("self_test()")
        );
        assertThat(cleanup)
            .contains("verify_frozen_source_identity")
            .contains("验收源码或 Git HEAD 在运行期间发生漂移");
    }

    @Test
    void containersRunFromLocallyResolvedImmutableImageIds() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("MAVEN_IMAGE=\"${MAVEN_IMAGE:-maven:3.9.9-eclipse-temurin-21}\"")
            .doesNotContain("MAVEN_IMAGE=\"${MAVEN_IMAGE:-maven:3.9-eclipse-temurin-21}\"")
            .contains("resolve_image_identity")
            .contains("verify_container_image")
            .contains("MYSQL_IMAGE_ID", "MAVEN_IMAGE_ID")
            .contains("MYSQL_IMAGE_REPO_DIGEST", "MAVEN_IMAGE_REPO_DIGEST")
            .contains("sha256:[0-9a-f]{64}")
            .contains("@sha256:")
            .contains("\"${MYSQL_IMAGE_ID}\"")
            .contains("\"${MAVEN_IMAGE_ID}\"")
            .contains(
                "\"${MAVEN_IMAGE_ID}\" \\\n"
                    + "  /usr/bin/mvn -f /workspace/backend/pom.xml")
            .doesNotContain("./mvnw -f /workspace/backend/pom.xml")
            .contains("mysqlImageId", "mysqlImageRepoDigest")
            .contains("mavenImageId", "mavenImageRepoDigest");

        assertThat(source)
            .doesNotContain("\"${MYSQL_IMAGE}\" \\\n  --log-bin-trust-function-creators=1")
            .doesNotContain("\"${MAVEN_IMAGE}\" \\\n  ./mvnw");
    }

    @Test
    void exactSurefireSuitesMustHaveExecutedAndMavenLogIsPrivateAndRedacted() throws Exception {
        String source = Files.readString(SCRIPT);

        assertThat(source)
            .contains("parse_surefire_evidence")
            .contains("LegacyDirectoryProjectionV82MysqlIntegrationTest")
            .contains("MainDirectoryV82IsolatedScriptContractTest")
            .contains("LEGACY_TESTS_EXECUTED", "CONTRACT_TESTS_EXECUTED")
            .contains("testsExecuted", "legacyProjection", "gateContract")
            .contains("MAVEN_LOG_FILE")
            .contains("capture_redacted_maven_log")
            .contains("scan_redacted_maven_log")
            .contains("secure_capture_file \"${MAVEN_LOG_FILE}\"")
            .contains("maven-redacted.log")
            .doesNotContain("docker logs \"${RECORDED_MAVEN_CONTAINER_ID}\" ||");

        String logScan = source.substring(
            source.indexOf("scan_redacted_maven_log()"),
            source.indexOf("parse_surefire_evidence()")
        );
        assertThat(logScan)
            .contains("os.O_NOFOLLOW", "os.fstat(descriptor)", "os.read(descriptor")
            .contains("current = os.stat(path, follow_symlinks=False)")
            .contains("before.st_uid != os.getuid()")
            .contains("stat.S_IMODE(before.st_mode) != 0o600")
            .contains("identity(before) != identity(after)")
            .doesNotContain("with open(path")
            .doesNotContain("os.lstat(path)");

        String surefireParser = source.substring(
            source.indexOf("parse_surefire_evidence()"),
            source.indexOf("parse_query_metrics_evidence()")
        );
        assertThat(surefireParser)
            .contains("os.O_NOFOLLOW", "os.fstat(descriptor)", "os.read(descriptor")
            .contains("current = os.stat(path, follow_symlinks=False)")
            .contains("before.st_uid != os.getuid()")
            .contains("stat.S_IMODE(before.st_mode) & 0o022")
            .contains("identity(before) != identity(after)")
            .contains("ET.fromstring(read_report_once(path))")
            .doesNotContain("ET.parse(path)")
            .doesNotContain("os.lstat(path)");

        String mavenRun = source.substring(
            source.indexOf("docker run -d", source.indexOf("prepare_maven_writable_mounts")),
            source.indexOf("for database in", source.indexOf("prepare_maven_writable_mounts"))
        );
        assertThat(mavenRun)
            .contains("capture_redacted_maven_log")
            .contains("parse_surefire_evidence")
            .doesNotContain("docker logs \"${RECORDED_MAVEN_CONTAINER_ID}\" ||");
    }

    @Test
    void queryMetricsAreParsedFromOnePrivateStableFileDescriptorSnapshot() throws Exception {
        String source = Files.readString(SCRIPT);
        String metricsParser = source.substring(
            source.indexOf("parse_query_metrics_evidence()"),
            source.indexOf("prepare_evidence()")
        );

        assertThat(metricsParser)
            .contains("os.O_NOFOLLOW", "os.fstat(descriptor)", "os.read(descriptor")
            .contains("current = os.stat(path, follow_symlinks=False)")
            .contains("before.st_uid != os.getuid()")
            .contains("stat.S_IMODE(before.st_mode) & 0o022")
            .contains("identity(before) != identity(after)")
            .contains("metrics = json.loads(content)")
            .contains("samples < 10")
            .contains("value > 1000")
            .doesNotContain("with open(path")
            .doesNotContain("os.lstat(path)");

        assertThat(source)
            .contains("parse_query_metrics_evidence")
            .contains("SECURE_EVIDENCE_TEST_REPLACE_PATH=\"\"")
            .contains("symlink Maven log was accepted")
            .contains("symlink Surefire XML was accepted")
            .contains("symlink query metrics were accepted")
            .contains("replaced Maven log inode was accepted")
            .contains("replaced Surefire inode was accepted")
            .contains("replaced query metrics inode was accepted")
            .doesNotContain("jq -r '.rootP95Ms' \"${METRICS_FILE}\"")
            .doesNotContain("jq -r '.depthP95Ms' \"${METRICS_FILE}\"")
            .doesNotContain("jq -r '.tailP95Ms' \"${METRICS_FILE}\"")
            .doesNotContain("jq -r '.samplesPerQuery' \"${METRICS_FILE}\"");
    }

    @Test
    void reportSeparatesPrecheckFromScaleAndDoesNotClaimHttpE2e() throws Exception {
        assertThat(SCRIPT).exists();
        String source = Files.readString(SCRIPT);
        String helperSha256 = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(
                Files.readAllBytes(FORMAL_HELPER)
            )
        );

        assertThat(source)
            .contains("summary.json")
            .contains("releaseEligible")
            .contains("DB_SCALE_PASS")
            .contains("PRECHECK_ONLY")
            .contains("httpE2e")
            .contains("false")
            .contains("FORMAL_READONLY_FINGERPRINT_HELPER")
            .contains("FORMAL_READONLY_HELPER_SHA256=" + helperSha256)
            .contains("FORMAL_READONLY_CONFIG_FILE")
            .contains("is_private_0600_config")
            .contains("FORMAL_READONLY_REQUIRED_PRINCIPAL")
            .contains("MAIN_DIRECTORY_FORMAL_READONLY_V3")
            .contains("SELECT_ONLY_VERIFIED")
            .contains("authenticatedPrincipal", "effectivePrincipal")
            .contains("principalIsRoot", "sessionReadOnly")
            .contains("requiredObjectsCovered", "missingRequiredObjects")
            .contains("prohibitedPrivileges", "normalizedGrants")
            .contains("FROZEN_FORMAL_HELPER")
            .contains("freeze_formal_helper")
            .contains("verify_frozen_formal_helper")
            .contains("FROZEN_FORMAL_CONFIG")
            .contains("freeze_formal_config")
            .contains("verify_frozen_formal_config")
            .contains("run_formal_helper")
            .contains("subprocess.run", "check=True", "timeout=120")
            .contains("formalHelperSha256", "formalConfigSha256")
            .contains("formalConfigTarget")
            .contains("flywayMaxVersion")
            .contains("flywayFailedCount")
            .contains("flywaySha256")
            .contains("auditPrefixSha256")
            .contains("auditDeltaSha256")
            .contains("formalAuditDelta")
            .contains("PASS_WITH_ALLOWED_AUDIT_APPEND")
            .contains("businessSha256")
            .contains("grantsSha256")
            .contains("core_audit_logs", "core_projects", "core_users")
            .contains("data_file_resources", "data_nas_directory_records")
            .contains("data_project_storage_workspaces", "flyway_schema_history")
            .contains("root|hermes_agent_ro")
            .contains("Formal business rows and the frozen audit prefix are fully normalized and hashed")
            .doesNotContain("不能证明逐行零变化")
            .contains("queryLatency")
            .contains("tailP95Ms")
            .contains("container-diagnostics.json")
            .contains("mysql-tail.log")
            .contains("oomKilled")
            .contains("DB scale result incorrectly became release eligible")
            .contains("MAIN_DIRECTORY_V82_METRICS_FILE")
            .contains("cleanup 130")
            .contains("prepare_summary_file")
            .contains("refuses summary symlink")
            .contains("refuses forged state")
            .contains("refuses symlink state")
            .contains("refuses unsafe owner or mode")
            .doesNotContain("FORMAL_FLYWAY_FINGERPRINT_HELPER");

        String helperRunner = source.substring(
            source.indexOf("run_formal_helper()"),
            source.indexOf("process_jar_fingerprint()")
        );
        assertThat(helperRunner)
            .contains("expected_keys")
            .contains("f\"{table}:SELECT\"")
            .contains("HELPER_SHA_EXPECTED")
            .contains("FORMAL_READONLY_REQUIRED_PRINCIPAL")
            .contains("HELPER_CONFIG=\"${FROZEN_FORMAL_CONFIG}\"")
            .contains("helper_status", "postcheck_status")
            .contains("verify_frozen_formal_target || postcheck_status=1")
            .contains("verify_frozen_formal_helper || postcheck_status=1")
            .contains("verify_frozen_docker_endpoint || postcheck_status=1")
            .contains("verify_frozen_docker_daemon_id || postcheck_status=1")
            .contains("verify_frozen_formal_container_id || postcheck_status=1")
            .contains("[[ \"${helper_status}\" -eq 0 ]] || return \"${helper_status}\"")
            .doesNotContain("HELPER_CONFIG=\"${FORMAL_READONLY_CONFIG_FILE}\"")
            .doesNotContain(")\" || return 1")
            .doesNotContain("|| true")
            .doesNotContain("data_asset_directory_bindings")
            .doesNotContain("SELECT:${schema}.");

        assertThat(source)
            .contains("python3() { return 23; }")
            .contains("SELF_TEST_FORMAL_POSTCHECK_COUNT")
            .contains("failed formal helper still executes every frozen identity postcheck");

        String cleanup = source.substring(
            source.indexOf("cleanup()"),
            source.indexOf("self_test()")
        );
        assertThat(cleanup)
            .contains("verify_frozen_formal_helper")
            .contains("verify_frozen_formal_target")
            .contains("FORMAL_AFTER=\"$(formal_fingerprint \"${FORMAL_AUDIT_BEFORE_MAX_ID}\")\"")
            .contains("正式业务/Flyway/授权/运行态或审计增量归因不满足门禁")
            .doesNotContain("formal_fingerprint || true");

        String summaryWriter = source.substring(
            source.indexOf("write_summary()"),
            source.indexOf("mysql_root()")
        );
        assertThat(summaryWriter)
            .contains("secure_capture_file \"${SUMMARY_TEMP_FILE}\"")
            .contains("publish_summary_atomically")
            .contains("--argjson releaseEligible false")
            .doesNotContain("DB_PASSWORD")
            .doesNotContain("ROOT_PASSWORD")
            .doesNotContain("JDBC")
            .doesNotContain("jdbc:");

        assertThat(source.lastIndexOf("prepare_evidence || die"))
            .isLessThan(source.lastIndexOf(
                "is_private_executable \"${FORMAL_READONLY_FINGERPRINT_HELPER}\""
            ));
    }

    @Test
    void formalFingerprintRechecksRuntimeAfterTheLongDatabaseSnapshot()
        throws Exception {
        String source = Files.readString(SCRIPT);
        String fingerprint = source.substring(
            source.indexOf("formal_fingerprint()"),
            source.indexOf("formal_audit_max_id()")
        );

        assertThat(fingerprint)
            .contains("pid_after", "jar_fingerprint_after", "health_after")
            .contains("helper_fingerprint=\"$(run_formal_helper")
            .contains("[[ \"${pid_after}\" == \"${pid}\"")
            .contains("&& \"${jar_fingerprint_after}\" == \"${jar_fingerprint}\"")
            .contains("&& \"${health_after}\" == \"${health}\"");

        assertThat(fingerprint.indexOf("run_formal_helper"))
            .isLessThan(fingerprint.indexOf("pid_after="));
    }

    @Test
    void mysqlGateCoversCursorDriftDigestExplainAndLatencyEvidence() throws Exception {
        assertThat(MYSQL_TEST).exists();
        String source = Files.readString(MYSQL_TEST);

        assertThat(source)
            .contains("directory_identity_digest IS NULL")
            .contains("captureFallbackCursor")
            .contains("fallbackCursor.cursor()")
            .contains("FILE_ACCESS_CONTEXT_INVALID")
            .contains("assertScanUpperDriftFailsClosed")
            .contains("assertMappingRootDriftFailsClosed")
            .contains("projectAllFilesToReady")
            .contains("migrate(url, \"81\")")
            .contains("relative_path = '目录-0000'")
            .contains("expectedFilesInFixedDirectory")
            .contains("assertDigestChecksRejectMalformedValues")
            .contains("assertSoftDeletedPathGetsANewHandle")
            .contains("assertWrongNonEmptyDigestFailsClosed")
            .contains("assertOrphanTreeRepair")
            .contains("assertPublishVersusFileUpdateFailsClosed")
            .contains("assertPublishVersusFileRenameFailsClosed")
            .contains("SET original_name = '业务改名后.ifc'")
            .contains("assertBatchVersusDirectoryMoveAndInsertDoesNotDeadlock")
            .contains("assertDirectoryInsertAfterPublishSnapshotBlocksReady")
            .contains("assertWorkspaceIdentityAndRootStorageDriftGates")
            .contains("assertCaseOnlyFilePathDriftMarksWorkspaceStale")
            .contains("assertCaseOnlyDirectoryPathDriftMarksWorkspaceStale")
            .contains("SET namespace_key = UPPER(namespace_key)")
            .contains("awaitSqlLockWait")
            .contains("trx.trx_state = 'LOCK WAIT'")
            .contains("SHOW ENGINE INNODB STATUS")
            .contains("data_project_storage_workspaces")
            .contains("assertClaimVersusFileWriteUsesOneLockOrder")
            .contains("readyKeysetPagingUsesDatabaseSortKeysForUnicodeAndLongChineseNames")
            .contains("@TestMethodOrder(MethodOrderer.OrderAnnotation.class)")
            .contains("@Order(Integer.MAX_VALUE)")
            .contains("\"\\u1c90\"")
            .contains("\"\\u10d0\"")
            .contains("\"构\".repeat(254) + \"甲\"")
            .contains("bounded number of batches")
            .contains("tailCursor")
            .contains("afterFileId")
            .contains("doesNotContain(\"OFFSET\")")
            .contains("RecordingNamedParameterJdbcTemplate")
            .contains("EXPLAIN ANALYZE")
            .contains("rootP95Ms")
            .contains("depthP95Ms")
            .contains("tailP95Ms")
            .contains("isLessThanOrEqualTo(1000L)")
            .contains("MAIN_DIRECTORY_V82_METRICS_FILE");

        String scriptSource = Files.readString(SCRIPT);
        assertThat(scriptSource)
            .doesNotContain("SCALE_RELEASE_ELIGIBLE")
            .contains("${helper_fingerprint}")
            .contains("auditPrefixSha256")
            .contains("auditDeltaSha256")
            .doesNotContain("${flyway}");
    }

    private static int countOccurrences(String source, String needle) {
        int count = 0;
        int cursor = 0;
        while ((cursor = source.indexOf(needle, cursor)) >= 0) {
            count++;
            cursor += needle.length();
        }
        return count;
    }
}
