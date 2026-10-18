package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class MainDirectoryV82HttpScriptContractTest {

    private static final Path SCRIPT = Path.of(
        "../../scripts/dev/check-main-directory-v82-http-isolated.sh"
    ).normalize();
    private static final Path FORMAL_HELPER = Path.of(
        "../../scripts/dev/main-directory-formal-readonly-fingerprint.sh"
    ).normalize();

    @Test
    void formalHelperV3CapturesOnlyHashedAuditPrefixAndStrictRefreshDelta()
        throws Exception {
        String helper = Files.readString(FORMAL_HELPER);

        assertThat(helper)
            .contains("MAIN_DIRECTORY_FORMAL_READONLY_V3")
            .contains("FORMAL_READONLY_AUDIT_AFTER_ID")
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
            .contains("project_id IS NULL AND operator_id IS NULL")
            .contains("REGEXP_LIKE(target_id, '^[A-Za-z0-9_-]{16}$', 'c')")
            .contains("REGEXP_LIKE(trace_id, '^[0-9a-f]{32}$', 'c')")
            .contains("JSON_TYPE(details_json) = 'OBJECT'")
            .contains("JSON_LENGTH(details_json) = 1")
            .contains("JSON_CONTAINS_PATH(details_json, 'one', '$.outcome') = 1")
            .contains("BINARY JSON_UNQUOTE(JSON_EXTRACT(details_json, '$.outcome'))")
            .contains("= BINARY 'SUCCESS'")
            .doesNotContain("\"auditRows\"")
            .doesNotContain("\"targetId\"")
            .doesNotContain("\"traceId\"")
            .doesNotContain("\"detailsJson\"");
    }

    @Test
    void httpGateUsesPreRunAuditMaxAsTheOnlyAfterBoundaryAndComparesFields()
        throws Exception {
        String source = source();
        String helperRunner = function(
            source,
            "run_formal_helper()",
            "freeze_formal_helper()"
        );
        String fingerprint = function(
            source,
            "formal_fingerprint()",
            "formal_audit_max_id()"
        );
        String transition = function(
            source,
            "validate_formal_transition()",
            "formal_transition_fixture()"
        );
        String cleanup = function(source, "cleanup()", "self_test()");

        assertThat(source)
            .contains("FORMAL_AUDIT_BEFORE_MAX_ID")
            .contains("FORMAL_AUDIT_BEFORE_MAX_ID=\"$(formal_audit_max_id \"${FORMAL_BEFORE}\")\"")
            .contains("formal_fingerprint after \"${FORMAL_AUDIT_BEFORE_MAX_ID}\"")
            .contains("PASS_WITH_ALLOWED_AUDIT_APPEND")
            .contains("releaseState\": \"NOT_RELEASED\"")
            .doesNotContain("\"${FORMAL_AFTER}\" == \"${FORMAL_BEFORE}\"");
        assertThat(helperRunner)
            .contains("HELPER_AUDIT_AFTER_ID")
            .contains("FORMAL_READONLY_AUDIT_AFTER_ID")
            .contains("MAIN_DIRECTORY_FORMAL_READONLY_V3")
            .contains("auditBoundaryId", "auditMaxId", "auditAutoIncrement")
            .contains("auditPrefixSha256")
            .contains("auditDeltaAllowedCount", "auditDeltaUnexpectedCount")
            .contains("auditDeltaGapCount", "auditAttribution")
            .contains("ALLOWED_MOBILE_REFRESH_ONLY")
            .doesNotContain("auditSha256");
        assertThat(fingerprint)
            .contains("run_formal_helper \"${audit_after_id}\"")
            .contains("health-before-helper", "health-after-helper")
            .contains("pid_before", "pid_after", "jar_before", "jar_after")
            .contains("\"${pid_after}\" == \"${pid_before}\"")
            .contains("\"${jar_after}\" == \"${jar_before}\"")
            .contains("database", "pid", "jarPathSha256", "jarSha256", "health")
            .doesNotContain("printf '%s|%s|UP|%s'");
        assertThat(fingerprint.indexOf("health-before-helper"))
            .isLessThan(fingerprint.indexOf("run_formal_helper \"${audit_after_id}\""));
        assertThat(fingerprint.indexOf("run_formal_helper \"${audit_after_id}\""))
            .isLessThan(fingerprint.indexOf("health-after-helper"));
        assertThat(occurrences(fingerprint, "assert_response_allowlist "))
            .isEqualTo(2);
        assertThat(transition)
            .contains("pid", "jarPathSha256", "jarSha256", "health")
            .contains("businessSha256", "flywaySha256", "grantsSha256")
            .contains("auditPrefixCount", "auditPrefixSha256")
            .contains("auditDeltaCount", "auditDeltaAllowedCount")
            .contains("auditDeltaUnexpectedCount", "auditDeltaGapCount")
            .contains("minimum != before_db[\"auditAutoIncrement\"]")
            .contains("after_db[\"auditDeltaGapCount\"] != 0")
            .contains("after_db[\"auditAutoIncrement\"] != maximum + 1")
            .contains("NO_AUDIT_DELTA", "ALLOWED_MOBILE_REFRESH_ONLY")
            .doesNotContain("targetId", "traceId", "detailsJson");
        assertThat(cleanup)
            .contains("validate_formal_transition")
            .contains("正式业务/Flyway/授权/运行态或审计增量归因不满足门禁")
            .doesNotContain("\"${FORMAL_AFTER}\" == \"${FORMAL_BEFORE}\"");
    }

    @Test
    void selfTestCoversAllowedUnknownPrefixBusinessAndMalformedTransitions()
        throws Exception {
        String selfTest = source().substring(source().indexOf("self_test()"));

        assertThat(selfTest)
            .contains("allowed audit append is accepted")
            .contains("zero audit append is accepted")
            .contains("unknown audit action is rejected")
            .contains("changed audit prefix is rejected")
            .contains("business row drift is rejected")
            .contains("new leading audit id gap is rejected")
            .contains("new internal audit id gap is rejected")
            .contains("new trailing audit id gap is rejected")
            .contains("zero-delta auto-increment drift is rejected")
            .contains("malformed audit delta is rejected");
    }

    @Test
    void finalizerPrecedesEveryRunPreflightAndFailureSummaryIsFailClosed() throws Exception {
        String source = source();

        int runBoundary = source.indexOf("if [[ \"${MODE}\" != \"--run\"");
        int finalizer = source.indexOf("trap cleanup EXIT", runBoundary);
        int dependencyPreflight = source.indexOf("for command in", runBoundary);
        int buildPreflight = source.indexOf("verify_build_manifest", runBoundary);

        assertThat(runBoundary).isGreaterThanOrEqualTo(0);
        assertThat(finalizer).isGreaterThan(runBoundary);
        assertThat(dependencyPreflight).isGreaterThan(finalizer);
        assertThat(buildPreflight).isGreaterThan(finalizer);
        assertThat(source)
            .contains("trap 'on_error", "FINALIZING", "NOT_MEASURED")
            .contains("[[ \"${exit_code}\" -ne 0 && \"${FAIL}\" -eq 0 ]]")
            .contains("[[ \"${exit_code}\" -eq 0 || \"${FAIL}\" -gt 0 ]] || fail")
            .contains("SUMMARY_TEMP_FILE", "os.link", "O_NOFOLLOW", "os.fsync")
            .contains("summary 并发发布只允许一个 no-clobber 胜者")
            .contains("stage=\"FAILED\"")
            .contains("httpE2eState", "projectionState", "buildState", "cleanupState")
            .doesNotContain("flyway: \"V82\"")
            .doesNotContain("directoryProjection: \"READY\"")
            .doesNotContain("coveragePercent: 100");
        assertThat(function(source, "write_summary()", "write_emergency_summary()"))
            .contains("os.link", "O_NOFOLLOW", "os.fsync")
            .doesNotContain("os.replace(temp, target)");
    }

    @Test
    void candidateUsesEmptyEnvironmentPrivateConfigLoopbackAndNoDefaultIdentity() throws Exception {
        String source = source();

        assertThat(source)
            .contains("env -i")
            .contains("PATH=\"${SAFE_JAVA_PATH}\"")
            .contains("HOME=\"${SAFE_JAVA_HOME}\"")
            .contains("LANG=\"${SAFE_JAVA_LANG}\"")
            .contains("--spring.config.location=\"classpath:/application.yml,file:${CONFIG_FILE}\"")
            .contains("assert_candidate_environment_clean")
            .contains("server.address=127.0.0.1")
            .contains("assert_loopback_listener")
            .contains("delivery.security.jwt.secret=${JWT_SECRET}")
            .contains("SEED_USERNAME=\"seed.disabled.${SHORT_ID}")
            .contains("SEED_PASSWORD=\"$(openssl rand")
            .contains("password_hash <> '{noop}${SEED_PASSWORD}'")
            .contains("information_schema.PROCESSLIST")
            .contains("CANDIDATE_CONNECTION_STATE")
            .contains("chmod 600 \"${CONFIG_FILE}\"")
            .contains("spring.task.scheduling.enabled=false")
            .contains("spring.profiles.active=main-directory-v82-candidate")
            .contains("spring.flyway.target=82")
            .contains("spring.task.scheduling.pool.size=1")
            .contains("spring.task.scheduling.thread-name-prefix=main-directory-v82-scheduling-")
            .contains("delivery.directory.projection.enabled=${projection_enabled}")
            .contains("delivery.directory.projection.candidate-worker-isolation.enabled=${projection_enabled}")
            .contains("delivery.asset.job-worker.enabled=false")
            .contains("delivery.asset.nas-scan-patrol.enabled=false")
            .contains("delivery.storage.objectification.queue-worker.enabled=false")
            .contains("delivery.storage.objectification.integrity-sweep.enabled=false")
            .contains("delivery.collaboration.model-upload.enabled=false")
            .contains("delivery.collaboration.model-upload-cleanup.enabled=false")
            .contains("delivery.collaboration.messaging.notifications.enabled=false")
            .contains("delivery.collaboration.messaging.notifications.worker-enabled=false")
            .contains("delivery.notification.data-steward.enabled=false")
            .contains("delivery.visualization.blender.enabled=false")
            .contains("bim.blender.enabled=false")
            .contains("delivery.bim-lw.activation.worker=false")
            .contains("delivery.bim-lw.activation.retry=false")
            .contains("non_projection_worker_fingerprint")
            .doesNotContain("spring.task.scheduling.enabled=true")
            .doesNotContain("platform.admin")
            .doesNotContain("Admin@123")
            .doesNotContain("{noop}123456");

        String startCandidate = function(source, "start_candidate()", "token_digest()");
        assertThat(startCandidate)
            .contains("env -i")
            .doesNotContain("\n  java ")
            .doesNotContain("JAVA_TOOL_OPTIONS")
            .doesNotContain("JDK_JAVA_OPTIONS")
            .doesNotContain("_JAVA_OPTIONS");
    }

    @Test
    void buildManifestBindsCurrentSourcesToTheExactJarAndSummaryRecordsBoth() throws Exception {
        String source = source();

        assertThat(source)
            .contains("BUILD_MANIFEST")
            .contains("FROZEN_BUILD_MANIFEST")
            .contains("FROZEN_APP_JAR")
            .contains("freeze_candidate_jar")
            .contains("freeze_and_verify_build_manifest")
            .contains("chmod 400 \"${FROZEN_APP_JAR}\"")
            .contains("os.chmod(frozen_manifest_path, 0o400)")
            .contains("source_tree_sha256")
            .contains("verify_build_manifest")
            .contains("verify_frozen_inputs_unchanged")
            .contains("CURRENT_SOURCE_SHA256")
            .contains("CANDIDATE_JAR_SHA256")
            .contains("BUILD_MANIFEST_SHA256")
            .contains("HTTP_GATE_SHA256")
            .contains("HTTP_CONTRACT_SHA256")
            .contains("bind_clean_gate_inputs")
            .contains("gateSha256")
            .contains("contractTestSha256")
            .contains("mavenResult")
            .contains("MAIN_DIRECTORY_V82_BUILD_V2")
            .contains("requiredGateSuites")
            .contains("required_gate_suites")
            .contains("jarMigrationSha256")
            .contains("javaBinRealpath", "javaBinSha256", "javaVersion")
            .contains("mavenWrapperSha256", "mavenWrapperPropertiesSha256")
            .contains("mavenVersion", "mavenJavaVersion", "repositoryPolicy")
            .contains("generatorSha256", "generatorContractSha256")
            .contains("CandidateDirectoryWorkerProfileTest")
            .contains("MessageNotificationDeliveryWorkerProfileTest")
            .contains("BlenderConversionWorkerProfileTest")
            .contains("AssetNasScanPatrolWorkerTest")
            .contains("V82__legacy_directory_projection.sql")
            .contains("sourceSha256", "jarSha256", "manifestSha256", "gitHead")
            .contains("buildState")
            .contains("BUILD_VERIFIED")
            .doesNotContain("jar tf \"${APP_JAR}\" | grep -q");

        String verifier = function(
            source,
            "freeze_and_verify_build_manifest()",
            "freeze_candidate_jar()"
        );
        assertThat(verifier)
            .contains("O_NOFOLLOW")
            .contains("os.read")
            .contains("hashlib.sha256(content)")
            .contains("json.loads(content.decode")
            .contains("os.fsync")
            .contains("FROZEN_BUILD_MANIFEST")
            .doesNotContain("Path(os.environ[\"MANIFEST_TO_CHECK\"]).read_text");
    }

    @Test
    void manifestAndToolchainInputsRemainFrozenForTheWholeRun() throws Exception {
        String source = source();
        String frozenCheck = function(
            source,
            "verify_frozen_inputs_unchanged()",
            "write_state_file()"
        );

        assertThat(source)
            .contains("BUILD_MANIFEST_GENERATOR_FILE")
            .contains("BUILD_MANIFEST_CONTRACT_FILE")
            .contains("MAVEN_WRAPPER_FILE")
            .contains("MAVEN_WRAPPER_PROPERTIES_FILE");
        assertThat(frozenCheck)
            .contains("FROZEN_BUILD_MANIFEST")
            .contains("BUILD_MANIFEST_SHA256")
            .contains("BUILD_GENERATOR_SHA256")
            .contains("BUILD_GENERATOR_CONTRACT_SHA256")
            .contains("MAVEN_WRAPPER_SHA256")
            .contains("MAVEN_WRAPPER_PROPERTIES_SHA256")
            .contains("verify_frozen_java_bin")
            .doesNotContain("shasum -a 256 \"${BUILD_MANIFEST}\"");
    }

    @Test
    void formalTargetDockerBinaryAndMysqlImageAreIndependentlyBound() throws Exception {
        String source = source();

        assertThat(source)
            .contains("FORMAL_READONLY_EXPECTED_CONTAINER")
            .contains("FORMAL_READONLY_EXPECTED_DATABASE")
            .contains("FORMAL_READONLY_EXPECTED_DOCKER_BIN")
            .contains("FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256")
            .contains("FORMAL_READONLY_EXPECTED_DOCKER_HOST")
            .contains("FORMAL_DOCKER_BIN_REALPATH")
            .contains("FORMAL_DOCKER_BIN_SHA256")
            .contains("FORMAL_DOCKER_BIN_IDENTITY")
            .contains("bind_reviewed_gate_docker_bin")
            .contains("docker()")
            .contains("\"${FORMAL_DOCKER_BIN_REALPATH}\" \"$@\"")
            .contains("verify_frozen_formal_docker_bin")
            .contains("dev", "ino", "size", "mtime_ns", "ctime_ns", "uid", "mode")
            .contains("bind_reviewed_docker_endpoint")
            .contains("verify_frozen_docker_endpoint")
            .contains("freeze_docker_daemon_id")
            .contains("verify_frozen_docker_daemon_id")
            .contains("freeze_formal_container_id")
            .contains("verify_frozen_formal_container_id")
            .contains("DOCKER_HOST")
            .contains("formalDockerEndpoint")
            .contains("MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN")
            .contains("MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256")
            .contains("bind_reviewed_java_bin")
            .contains("verify_frozen_java_bin")
            .contains("JAVA_BIN_IDENTITY")
            .contains("verify_candidate_java_process")
            .contains("javaBinRealpath", "javaBinSha256")
            .contains("MYSQL_IMAGE_ID")
            .contains("MYSQL_IMAGE_REPO_DIGEST")
            .contains("resolve_mysql_image")
            .contains("\"${MYSQL_IMAGE_ID}\"")
            .contains("formalExpectedTarget")
            .contains("formalDockerBin")
            .contains("mysqlImageRepoDigest");

        String dockerFunction = function(
            source,
            "# Every lifecycle call additionally verifies",
            "freeze_docker_daemon_id()"
        );
        assertThat(dockerFunction)
            .contains("verify_frozen_docker_daemon_id")
            .contains("raw_reviewed_docker")
            .doesNotContain("freeze_docker_daemon_id");
        assertThat(function(
            source,
            "raw_reviewed_docker()",
            "# Every lifecycle call additionally verifies"
        )).contains("verify_frozen_formal_docker_bin")
            .contains("verify_frozen_docker_endpoint");
        assertThat(function(
            source,
            "freeze_docker_daemon_id()",
            "verify_frozen_docker_daemon_id()"
        )).contains("raw_reviewed_docker")
            .doesNotContain("$(docker info");
    }

    @Test
    void failedRuntimeCommandsStillRunPostChecksAndJavaUsesKernelExecutableEvidence()
        throws Exception {
        String source = source();
        String rawDocker = function(
            source,
            "raw_reviewed_docker()",
            "# Every lifecycle call additionally verifies"
        );
        String docker = function(
            source,
            "docker()",
            "freeze_docker_daemon_id()"
        );
        String javaBinding = function(
            source,
            "bind_reviewed_java_bin()",
            "verify_frozen_java_bin()"
        );
        String candidateProcess = function(
            source,
            "verify_candidate_java_process()",
            "start_candidate()"
        );
        String formalHelper = function(
            source,
            "run_formal_helper()",
            "freeze_formal_helper()"
        );

        assertThat(rawDocker)
            .contains("if env -i")
            .contains("status=$?")
            .contains("verify_frozen_formal_docker_bin")
            .contains("verify_frozen_docker_endpoint");
        assertThat(rawDocker.lastIndexOf("verify_frozen_formal_docker_bin"))
            .isGreaterThan(rawDocker.indexOf("status=$?"));

        assertThat(docker)
            .contains("if raw_reviewed_docker \"$@\"")
            .contains("status=$?")
            .contains("verify_frozen_docker_daemon_id");
        assertThat(docker.lastIndexOf("verify_frozen_docker_daemon_id"))
            .isGreaterThan(docker.indexOf("status=$?"));

        assertThat(javaBinding)
            .contains("if version_line=\"$(env -i")
            .contains("status=$?")
            .contains("verify_frozen_java_bin");
        assertThat(javaBinding.lastIndexOf("verify_frozen_java_bin"))
            .isGreaterThan(javaBinding.indexOf("status=$?"));

        assertThat(formalHelper)
            .contains("if result=\"$(")
            .contains("helper_status=$?")
            .contains("postcheck_status")
            .contains("verify_frozen_formal_container_id");
        assertThat(formalHelper.lastIndexOf("verify_frozen_formal_container_id"))
            .isGreaterThan(formalHelper.indexOf("helper_status=$?"));

        assertThat(candidateProcess)
            .contains("platform.system()")
            .contains("proc_pidpath")
            .contains("/proc/{pid}/exe")
            .contains("os.readlink")
            .contains("os.O_NOFOLLOW")
            .contains("EXPECTED_JAVA_SHA")
            .contains("EXPECTED_JAVA_IDENTITY")
            .doesNotContain("method = \"ps-command\"");
    }

    @Test
    void dockerOwnershipIsTriStateAndCleanupRequiresTheRecordedContainerId() throws Exception {
        String source = source();

        assertThat(source)
            .contains("container_state()")
            .contains("EXISTS", "ABSENT", "UNKNOWN")
            .contains("CONTAINER_ID_FILE")
            .contains("--cidfile", "classify_container_inspect")
            .contains("RECORDED_CONTAINER_ID")
            .contains("actual_container_id")
            .contains("docker rm -f -- \"${RECORDED_CONTAINER_ID}\"")
            .contains("容器状态 UNKNOWN")
            .contains("容器 ID 与本轮记录不一致")
            .contains("精确容器 ID 未确认清理")
            .doesNotContain("container_exists()")
            .doesNotContain("docker system prune")
            .doesNotContain("docker rm -f $(")
            .doesNotContain("kill $(lsof");
    }

    @Test
    void everyHttpArtifactUsesHeaderAndDtoAllowlistsAndPrivateRedactedLogs() throws Exception {
        String source = source();

        assertThat(source)
            .contains("capture_http()")
            .contains("assert_headers_allowlist")
            .contains("assert_response_allowlist")
            .contains("assert_sensitive_free_artifact")
            .contains("AUTH_CURL_CONFIG")
            .contains("candidate-sanitized.log")
            .contains("sanitize_candidate_log")
            .contains("ROOT_FIRST_BODY", "ROOT_SECOND_BODY", "ROOT_ALL_BODY")
            .contains("ENTRIES_A_BODY", "ENTRIES_B_BODY", "ENTRIES_C_BODY")
            .contains("SEARCH_BODY", "DETAIL_BODY")
            .contains("UNAUTH_BODY", "REVOKED_BODY")
            .contains("browser", "detail", "error")
            .contains("storage_uri", "storage_key", "object_key", "access_key")
            .doesNotContain("AUTH_HEADER=\"Authorization: Bearer")
            .doesNotContain("-H \"${AUTH_HEADER}\"")
            .doesNotContain("tail -n 160 \"${LOG_FILE}\" >&2")
            .doesNotContain("tail -n 180 \"${LOG_FILE}\" >&2");

        assertThat(occurrences(source, "assert_http_artifact ")).isGreaterThanOrEqualTo(12);
    }

    @Test
    void formalHelperHasPrivateConfigTimeoutStrongExitAndReadOnlyFingerprints() throws Exception {
        String source = source();
        String helperSha256 = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(
                Files.readAllBytes(FORMAL_HELPER)
            )
        );

        assertThat(source)
            .contains("FORMAL_READONLY_FINGERPRINT_HELPER")
            .contains("FORMAL_READONLY_HELPER_SHA256=" + helperSha256)
            .contains("FORMAL_READONLY_CONFIG_FILE")
            .contains("is_private_0600_config")
            .contains("FROZEN_FORMAL_CONFIG", "freeze_formal_config")
            .contains("verify_frozen_formal_config")
            .contains("chmod 400")
            .contains("run_formal_helper()")
            .contains("subprocess.run")
            .contains("check=True")
            .contains("timeout=120")
            .contains("MAIN_DIRECTORY_FORMAL_READONLY_V3")
            .contains("principalMode", "SELECT_ONLY_VERIFIED")
            .contains("authenticatedPrincipal", "effectivePrincipal")
            .contains("principalIsRoot", "sessionReadOnly")
            .contains("requiredObjectsCovered", "missingRequiredObjects")
            .contains("prohibitedPrivileges", "normalizedGrants")
            .contains("FORMAL_READONLY_REQUIRED_PRINCIPAL")
            .contains("@localhost")
            .contains("FROZEN_FORMAL_HELPER", "freeze_formal_helper")
            .contains("formalHelperSha256", "formalConfigSha256")
            .contains("formalConfigTarget")
            .contains("helper_mode", "helper_sha")
            .contains("core_audit_logs", "core_projects", "core_users")
            .contains("data_file_resources", "data_nas_directory_records")
            .contains("data_project_storage_workspaces", "flyway_schema_history")
            .contains("flywaySha256", "businessSha256", "grantsSha256")
            .contains("auditPrefixSha256", "auditDeltaSha256")
            .contains("formalAuditDelta")
            .contains("PASS_WITH_ALLOWED_AUDIT_APPEND")
            .contains("formal_fingerprint")
            .contains("FORMAL_AFTER", "FORMAL_BEFORE")
            .contains("正式业务/Flyway/授权/运行态或审计增量归因不满足门禁")
            .doesNotContain("业务聚合哨兵前后一致")
            .doesNotContain("不能证明逐行零变化")
            .doesNotContain("FORMAL_FLYWAY_FINGERPRINT_HELPER");

        String formalHelper = function(
            source,
            "run_formal_helper()",
            "process_jar_fingerprint()"
        );
        assertThat(formalHelper)
            .doesNotContain("|| true")
            .doesNotContain("assert ")
            .contains("python3 -I")
            .contains("effectivePrincipal")
            .contains("f\"{table}:SELECT\"")
            .contains("HELPER_SHA_EXPECTED")
            .contains("FORMAL_READONLY_REQUIRED_PRINCIPAL")
            .doesNotContain("FORMAL_READONLY_REQUIRED_SCHEMA")
            .doesNotContain("data_asset_directory_bindings")
            .doesNotContain("SELECT:${schema}.");

        assertThat(function(source, "run_formal_helper()", "process_jar_fingerprint()"))
            .contains("HELPER_CONFIG=\"${FROZEN_FORMAL_CONFIG}\"")
            .doesNotContain("HELPER_CONFIG=\"${FORMAL_READONLY_CONFIG_FILE}\"");
    }

    @Test
    void pythonSafetyChecksCannotBeDisabledByOptimization() throws Exception {
        String source = source();

        assertThat(source)
            .contains("python3 -I")
            .doesNotContain("python3 - <<'PY'")
            .doesNotContain("assert ");
    }

    @Test
    void runRequiresTheDirectoryOnlyProfileMarkerBeforeAnyHttpAssertion() throws Exception {
        String source = source();

        int runBoundary = source.indexOf("if [[ \"${MODE}\" != \"--run\"");
        int formalAccess = source.indexOf("FORMAL_BEFORE=", runBoundary);
        int dockerCreate = source.indexOf("docker run -d", runBoundary);
        int candidateStart = source.indexOf("start_candidate true servlet", dockerCreate);
        int markerVerification = source.indexOf(
            "verify_candidate_worker_isolation_marker", candidateStart
        );
        int firstHttpRoute = source.indexOf("capture_http \"unauth\"", markerVerification);

        assertThat(formalAccess).isGreaterThan(runBoundary);
        assertThat(dockerCreate).isGreaterThan(formalAccess);
        assertThat(candidateStart).isGreaterThan(dockerCreate);
        assertThat(markerVerification).isGreaterThan(candidateStart);
        assertThat(firstHttpRoute).isGreaterThan(markerVerification);
        assertThat(source)
            .contains("MAIN_DIRECTORY_V82_DIRECTORY_ONLY_PROFILE_VERIFIED")
            .contains("spring.main.lazy-initialization=false")
            .contains("VERIFIED_DIRECTORY_ONLY_BEAN_PROFILE")
            .contains("runtimeWorkerIsolation")
            .contains("hermes_agent_ro")
            .contains("当前 main 环境没有合规专用只读账号")
            .contains("formal_readonly_principal_preflight")
            .doesNotContain("BLOCKED_PENDING_BEAN_PROFILE");
    }

    @Test
    void gateStillRunsTheRealProjectionAndFourMobileRoutesWithoutClaimingRelease() throws Exception {
        String source = source();

        assertThat(source)
            .contains("CANDIDATE_PORT=18184")
            .contains("READY:READY:3:3:0")
            .contains("coverage=100%")
            .contains("/api/mobile/v1/projects/${PROJECT_ID}/files-v2/root")
            .contains("/directories/${DEEP_A_ID}/entries")
            .contains("/files-v2/search")
            .contains("/files/${DEEP_FILE_ID}")
            .contains("V82_HTTP_UNIQUE_")
            .contains("深层目录A/深化目录B/交付目录C")
            .contains("ldh_${DEEP_A_DIGEST}")
            .contains("lfh_${DEEP_ASSET_UUID}")
            .contains("分页前后无重复资源")
            .contains("目录、搜索、详情身份一致")
            .contains("项目成员撤权后旧移动 token 立即失效")
            .contains("releaseEligible", "NOT_RELEASED", "HTTP_E2E_PASS")
            .contains("BIM lightweight binding remains blocked")
            .contains("formalWorkerOperation", "NOT_OPERATED_BY_THIS_GATE")
            .doesNotContain("formalWorkerEnabled");
    }

    private static String source() throws Exception {
        assertThat(SCRIPT).exists();
        return Files.readString(SCRIPT);
    }

    private static String function(String source, String start, String end) {
        int startIndex = source.indexOf(start);
        int endIndex = source.indexOf(end, startIndex);
        assertThat(startIndex).isGreaterThanOrEqualTo(0);
        assertThat(endIndex).isGreaterThan(startIndex);
        return source.substring(startIndex, endIndex);
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        int index = 0;
        while ((index = source.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
