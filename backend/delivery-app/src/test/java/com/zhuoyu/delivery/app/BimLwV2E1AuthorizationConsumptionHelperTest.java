package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class BimLwV2E1AuthorizationConsumptionHelperTest {

    private static final Path BUILD = Path.of(
        "../../scripts/dev/build-bim-lw2-e1-consumption-helper.sh"
    ).normalize();
    private static final Path SOURCE = Path.of(
        "../../scripts/dev/native/bim-lw2-e1-consume-authorization.c"
    ).normalize();
    private static final String KEY_ID = "zhuoyu-mainagent-bim-lw2-v1";
    private static final String GIT_SHA = "c".repeat(40);
    private static final String E0_GIT_SHA = "d".repeat(40);
    private static final String SOURCE_ONE_SHA = "e".repeat(64);
    private static final String SOURCE_TWO_SHA = "f".repeat(64);
    private static final String PRINCIPAL_SHA = "7".repeat(64);
    private static final String BUCKET_SCOPE_SHA = "8".repeat(64);
    private static final String NONCE = "1".repeat(64);

    Path temporaryDirectory;

    private KeyPair issuer;
    private Path issuerPublicKey;
    private String issuerPublicKeySha256;
    private Path formalStateAnchor;
    private Path formalStateUserParent;

    @AfterEach
    void removePrivateFixtureRoot() throws Exception {
        if (temporaryDirectory == null || !Files.exists(temporaryDirectory)) {
            return;
        }
        try (var paths = Files.walk(temporaryDirectory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void signedAuthorizationHasOneWinnerAndNonceReplayIsGlobal()
        throws Exception {
        prepareIssuer();
        Path helper = buildHelper();
        Path ledger = privateDirectory("ledger");
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            .minusSeconds(5);
        Evidence evidence = evidence("e1test01", NONCE, issuedAt);
        String request = request(evidence);
        Process first = start(helper, ledger);
        Process second = start(helper, ledger);
        write(first, request);
        write(second, request);
        Result firstResult = finish(first);
        Result secondResult = finish(second);

        List<Result> results = List.of(firstResult, secondResult);
        assertThat(results.stream().filter(result -> result.exitCode() == 0))
            .as(results.toString())
            .hasSize(1);
        assertThat(results.stream().filter(result -> result.exitCode() == 4))
            .hasSize(1);
        Result winner = results.stream()
            .filter(result -> result.exitCode() == 0)
            .findFirst().orElseThrow();
        assertThat(winner.output())
            .contains("BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_RECEIPT_V3")
            .contains("\"status\":\"CONSUMED\"")
            .contains("\"authorizationSha256\":\"" + evidence.authorizationSha256())
            .contains("\"signedIamReceiptSha256\":\"" + evidence.iamSha256())
            .contains("\"e0ReceiptSha256\":\"" + evidence.e0Sha256())
            .contains("\"formalSnapshotConfigPathSha256\":\""
                + evidence.formalConfigPathSha256())
            .contains("\"formalSnapshotConfigSha256\":\""
                + evidence.formalConfigSha256())
            .contains("\"formalStateRootDevice\":"
                + evidence.formalStateRootDevice())
            .contains("\"formalStateRootInode\":"
                + evidence.formalStateRootInode())
            .contains("\"formalGuardPathSha256\":\""
                + evidence.formalGuardPathSha256())
            .contains("\"formalGuardSha256\":\""
                + evidence.formalGuardSha256())
            .contains("\"formalGuardDevice\":"
                + evidence.formalGuardDevice())
            .contains("\"formalGuardInode\":"
                + evidence.formalGuardInode())
            .contains("\"formalSnapshotHelperPathSha256\":\""
                + evidence.formalSnapshotHelperPathSha256())
            .contains("\"formalSnapshotHelperSha256\":\""
                + evidence.formalSnapshotHelperSha256())
            .contains("\"formalSnapshotHelperDevice\":"
                + evidence.formalSnapshotHelperDevice())
            .contains("\"formalSnapshotHelperInode\":"
                + evidence.formalSnapshotHelperInode())
            .contains("\"canaryExecutorPathSha256\":\""
                + evidence.canaryExecutor().pathSha256())
            .contains("\"canaryExecutorSha256\":\""
                + evidence.canaryExecutor().sha256())
            .contains("\"canaryExecutorDevice\":"
                + evidence.canaryExecutor().device())
            .contains("\"canaryExecutorInode\":"
                + evidence.canaryExecutor().inode())
            .contains("\"canaryExecutorSize\":"
                + evidence.canaryExecutor().size())
            .contains("\"canaryExecutorMode\":365")
            .contains("\"prebuiltTestRunnerPathSha256\":\""
                + evidence.prebuiltTestRunner().pathSha256())
            .contains("\"prebuiltTestRunnerSha256\":\""
                + evidence.prebuiltTestRunner().sha256())
            .contains("\"prebuiltTestRunnerDevice\":"
                + evidence.prebuiltTestRunner().device())
            .contains("\"prebuiltTestRunnerInode\":"
                + evidence.prebuiltTestRunner().inode())
            .contains("\"prebuiltTestRunnerSize\":"
                + evidence.prebuiltTestRunner().size())
            .contains("\"prebuiltTestRunnerMode\":365")
            .contains("\"authorizationNonceSha256\":\"" + nonceKey(NONCE));

        String marker = nonceKey(NONCE) + ".consumed";
        String audit = nonceKey(NONCE) + ".ledger.json";
        try (var files = Files.list(ledger)) {
            assertThat(files.map(path -> path.getFileName().toString()).toList())
                .containsExactlyInAnyOrder(marker, audit);
        }
        assertThat(Files.readString(ledger.resolve(marker)))
            .contains("BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_MARKER_V1")
            .contains("\"authorizationNonceSha256\":\"" + nonceKey(NONCE))
            .contains("\"authorizationSha256\":\""
                + evidence.authorizationSha256())
            .contains("\"canaryExecutorPathSha256\":\""
                + evidence.canaryExecutor().pathSha256())
            .contains("\"canaryExecutorSha256\":\""
                + evidence.canaryExecutor().sha256())
            .contains("\"canaryExecutorDevice\":"
                + evidence.canaryExecutor().device())
            .contains("\"canaryExecutorInode\":"
                + evidence.canaryExecutor().inode())
            .contains("\"canaryExecutorSize\":"
                + evidence.canaryExecutor().size())
            .contains("\"canaryExecutorMode\":365")
            .contains("\"prebuiltTestRunnerPathSha256\":\""
                + evidence.prebuiltTestRunner().pathSha256())
            .contains("\"prebuiltTestRunnerSha256\":\""
                + evidence.prebuiltTestRunner().sha256())
            .contains("\"prebuiltTestRunnerDevice\":"
                + evidence.prebuiltTestRunner().device())
            .contains("\"prebuiltTestRunnerInode\":"
                + evidence.prebuiltTestRunner().inode())
            .contains("\"prebuiltTestRunnerSize\":"
                + evidence.prebuiltTestRunner().size())
            .contains("\"prebuiltTestRunnerMode\":365");
        assertThat(Files.readString(ledger.resolve(audit)))
            .isEqualTo(winner.output());

        Evidence secondRun = evidence("e1test02", NONCE, issuedAt);
        Process replay = start(helper, ledger);
        write(replay, request(secondRun));
        Result replayResult = finish(replay);
        assertThat(replayResult.exitCode()).isEqualTo(4);
        assertThat(replayResult.output()).contains("REPLAY_REJECTED");
    }

    @Test
    void malformedRequestAndUnprovisionedDefaultFailClosed() throws Exception {
        prepareIssuer();
        Path helper = buildHelper();
        Evidence evidence = evidence(
            "e1test03",
            "2".repeat(64),
            Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(5)
        );
        Process malformed = start(helper, privateDirectory("bad-ledger"));
        write(malformed, request(evidence).replace(
            "\"projectId\":505", "\"projectId\":506"
        ));
        Result malformedResult = finish(malformed);
        assertThat(malformedResult.exitCode()).isEqualTo(3);
        assertThat(malformedResult.output()).contains("REQUEST_REJECTED");

        Path unconfigured = buildUnconfiguredHelper();
        Process unprovisioned = new ProcessBuilder(
            unconfigured.toString(), "--consume-v1"
        ).redirectErrorStream(true).start();
        Result defaultResult = finish(unprovisioned);
        assertThat(defaultResult.exitCode()).isNotZero();
        assertThat(defaultResult.output()).contains("NOT_PROVISIONED");
    }

    @Test
    void forgedExpiredAndWrongScopeEvidenceFailBeforeConsumption()
        throws Exception {
        prepareIssuer();
        Path helper = buildHelper();
        Path ledger = privateDirectory("rejected-ledger");
        Evidence valid = evidence(
            "e1test04",
            "3".repeat(64),
            Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(5)
        );

        Path forgedAuthorization = privateFile(
            "forged-auth.json",
            Files.readString(valid.authorization()).replace(
                "\"projectId\":505", "\"projectId\":506"
            )
        );
        Evidence forged = valid.withAuthorization(
            forgedAuthorization, sha256(forgedAuthorization)
        );
        assertRejected(helper, ledger, forged, "AUTHORIZATION_REJECTED");

        Evidence expired = evidence(
            "e1test05",
            "4".repeat(64),
            Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(901)
        );
        assertRejected(helper, ledger, expired, "AUTHORIZATION_REJECTED");

        Path forgedIam = privateFile(
            "forged-iam.json",
            Files.readString(valid.iam()).replace(
                "\"writeAllowed\":false", "\"writeAllowed\":true"
            )
        );
        Evidence wrongIam = valid.withIam(forgedIam, sha256(forgedIam));
        assertRejected(helper, ledger, wrongIam, "AUTHORIZATION_REJECTED");

        try (var files = Files.list(ledger)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void validSignaturesCannotBroadenScopeOrRebindPrerequisites()
        throws Exception {
        prepareIssuer();
        Path helper = buildHelper();
        Path ledger = privateDirectory("signed-scope-rejections");
        Evidence valid = evidence(
            "e1test06",
            "5".repeat(64),
            Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(5)
        );

        Evidence writeCapableIam = replaceSignedIam(
            valid,
            "signed-write-capable-iam",
            payload -> payload.replace(
                "\"writeAllowed\":false", "\"writeAllowed\":true"
            )
        );
        assertRejected(
            helper, ledger, writeCapableIam, "AUTHORIZATION_REJECTED"
        );

        Evidence missingListIam = replaceSignedIam(
            valid,
            "signed-missing-list-iam",
            payload -> payload.replace(
                "[\"s3:GetObject\",\"s3:ListBucket\"]",
                "[\"s3:GetObject\"]"
            )
        );
        assertRejected(
            helper, ledger, missingListIam, "AUTHORIZATION_REJECTED"
        );

        Evidence wrongProject = replaceSignedAuthorization(
            valid,
            "signed-wrong-project-authorization.json",
            payload -> payload.replace(
                "\"projectId\":505", "\"projectId\":506"
            )
        );
        assertRejected(helper, ledger, wrongProject, "AUTHORIZATION_REJECTED");

        Path reboundE0 = privateFile(
            valid.e0().getParent().resolve("request-rebound-e0.json"),
            Files.readString(valid.e0()).replace(
                "\"passCount\":8", "\"passCount\":9"
            )
        );
        Evidence requestOnlyRebind = valid.withE0(reboundE0, sha256(reboundE0));
        assertRejected(
            helper, ledger, requestOnlyRebind, "AUTHORIZATION_REJECTED"
        );

        try (var files = Files.list(ledger)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void legacyV1AndChangedFormalBindingsFailBeforeConsumption()
        throws Exception {
        prepareIssuer();
        Path helper = buildHelper();
        Path ledger = privateDirectory("formal-binding-rejections");
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            .minusSeconds(5);

        Evidence legacy = evidence("e1test07", "6".repeat(64), issuedAt);
        Evidence signedV1 = replaceSignedAuthorization(
            legacy,
            "signed-v1-authorization.json",
            payload -> payload.replace(
                "BIM_LW2_E1_TWO_IFC_AUTHORIZATION_V2",
                "BIM_LW2_E1_TWO_IFC_AUTHORIZATION_V1"
            )
        );
        assertRejected(helper, ledger, signedV1, "AUTHORIZATION_REJECTED");

        Evidence changedConfig = evidence(
            "e1test08", "9".repeat(64), issuedAt
        );
        Files.writeString(
            changedConfig.formalConfig(),
            "{\"schemaVersion\":\"BIM_LW2_FORMAL_SNAPSHOT_CONFIG_V1\","
                + "\"changed\":true}",
            StandardCharsets.UTF_8
        );
        assertRejected(
            helper, ledger, changedConfig, "AUTHORIZATION_REJECTED"
        );

        Evidence replacedStateRoot = evidence(
            "e1test09", "a".repeat(64), issuedAt
        );
        Path stateRootPath = replacedStateRoot.formalStateRoot();
        Files.delete(stateRootPath);
        Files.createDirectory(stateRootPath);
        Files.setPosixFilePermissions(
            stateRootPath, PosixFilePermissions.fromString("rwx------")
        );
        clearAcl(stateRootPath);
        assertRejected(
            helper, ledger, replacedStateRoot, "AUTHORIZATION_REJECTED"
        );

        Evidence permissiveStateRoot = evidence(
            "e1test10", "b".repeat(64), issuedAt
        );
        Files.setPosixFilePermissions(
            permissiveStateRoot.formalStateRoot(),
            PosixFilePermissions.fromString("rwxrwx---")
        );
        assertRejected(
            helper, ledger, permissiveStateRoot, "AUTHORIZATION_REJECTED"
        );

        Evidence writableAncestor = evidence(
            "e1test11", "c".repeat(64), issuedAt
        );
        Files.setPosixFilePermissions(
            writableAncestor.formalStateRoot().getParent(),
            PosixFilePermissions.fromString("rwxrwx---")
        );
        assertRejected(
            helper, ledger, writableAncestor, "AUTHORIZATION_REJECTED"
        );

        Evidence changedGuard = evidence(
            "e1test12", "d".repeat(64), issuedAt
        );
        Files.writeString(
            changedGuard.formalGuard(),
            "#!/bin/bash -p\nexit 9\n",
            StandardCharsets.UTF_8
        );
        assertRejected(
            helper, ledger, changedGuard, "AUTHORIZATION_REJECTED"
        );

        Evidence replacedHelper = evidence(
            "e1test13", "e".repeat(64), issuedAt
        );
        Path helperPath = replacedHelper.formalSnapshotHelper();
        Files.delete(helperPath);
        ownedReadonlySource(helperPath, "raise SystemExit(7)\n");
        assertRejected(
            helper, ledger, replacedHelper, "AUTHORIZATION_REJECTED"
        );

        Evidence executableMismatchBase = evidence(
            "e1test14", "f".repeat(64), issuedAt
        );
        Evidence executableMismatch = replaceSignedAuthorization(
            executableMismatchBase,
            "changed-executor-authorization.json",
            payload -> payload.replace(
                "\"canaryExecutorSha256\":\""
                    + executableMismatchBase.canaryExecutor().sha256() + "\"",
                "\"canaryExecutorSha256\":\"" + "0".repeat(64) + "\""
            )
        );
        assertRejected(
            helper, ledger, executableMismatch, "AUTHORIZATION_REJECTED"
        );

        Evidence runnerMismatchBase = evidence(
            "e1test15", "0".repeat(64), issuedAt
        );
        Evidence runnerMismatch = replaceSignedAuthorization(
            runnerMismatchBase,
            "changed-runner-authorization.json",
            payload -> payload.replace(
                "\"prebuiltTestRunnerMode\":365",
                "\"prebuiltTestRunnerMode\":364"
            )
        );
        assertRejected(
            helper, ledger, runnerMismatch, "AUTHORIZATION_REJECTED"
        );

        try (var files = Files.list(ledger)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void sourcePinsRsaCanonicalEvidenceAndDurableGlobalConsumption()
        throws Exception {
        String source = Files.readString(SOURCE);
        String build = Files.readString(BUILD);

        assertThat(source)
            .contains("BIM_LW2_E1_TWO_IFC_AUTHORIZATION_V2")
            .contains("BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_REQUEST_V3")
            .contains("BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_RECEIPT_V3")
            .contains("BIM_LW2_FORMAL_IAM_ATTESTATION_V1")
            .contains("BIM_LW2_V82_V83_MYSQL_COMPONENT_RECEIPT_V1")
            .contains("RSA-SHA256")
            .contains("/usr/bin/openssl")
            .contains("E1_ISSUER_KEY_SHA256 \"UNCONFIGURED\"")
            .contains("E1_AUTHORIZATION_NONCE_DOMAIN")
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
            .contains("O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW")
            .contains("fsync(marker_fd)")
            .contains("fsync(ledger_fd)")
            .contains("fsync(root_fd)")
            .contains("REPLAY_REJECTED")
            .contains("--self-test-root")
            .contains("E1_DEFAULT_LEDGER_ROOT")
            .contains("geteuid() != 0 || getuid() == 0");
        assertThat(build)
            .contains("-Wall")
            .contains("-Wextra")
            .contains("-Werror")
            .contains("E1_ISSUER_KEY_PATH")
            .contains("E1_ISSUER_KEY_SHA256")
            .contains("E1_ISSUER_KEY_ID")
            .contains("bim-lw2-e1-consume-authorization.c");
    }

    private void assertRejected(
        Path helper,
        Path ledger,
        Evidence evidence,
        String code
    ) throws Exception {
        Process process = start(helper, ledger);
        write(process, request(evidence));
        Result result = finish(process);
        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.output()).contains(code);
    }

    private void prepareIssuer() throws Exception {
        temporaryDirectory = Files.createTempDirectory(
            Path.of("/private/tmp"), "bim-lw2-e1-auth-"
        );
        Files.setPosixFilePermissions(
            temporaryDirectory, PosixFilePermissions.fromString("rwx------")
        );
        clearAcl(temporaryDirectory);
        formalStateAnchor = Files.createDirectory(
            temporaryDirectory.resolve("formal-state-anchor")
        );
        Files.setPosixFilePermissions(
            formalStateAnchor, PosixFilePermissions.fromString("rwx--x--x")
        );
        clearAcl(formalStateAnchor);
        long owner = unixIdentity(temporaryDirectory, "unix:uid");
        formalStateUserParent = Files.createDirectory(
            formalStateAnchor.resolve(Long.toString(owner))
        );
        Files.setPosixFilePermissions(
            formalStateUserParent,
            PosixFilePermissions.fromString("rwx------")
        );
        clearAcl(formalStateUserParent);
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        issuer = generator.generateKeyPair();
        String encoded = Base64.getMimeEncoder(64, new byte[]{'\n'})
            .encodeToString(issuer.getPublic().getEncoded());
        issuerPublicKey = privateFile(
            "issuer-public.pem",
            "-----BEGIN PUBLIC KEY-----\n" + encoded
                + "\n-----END PUBLIC KEY-----\n"
        );
        issuerPublicKeySha256 = sha256(issuerPublicKey);
    }

    private Evidence evidence(String runId, String nonce, Instant issuedAt)
        throws Exception {
        Path evidenceRoot = privateDirectory("evidence-" + runId);
        Path formalConfig = privateMutableFile(
            evidenceRoot.resolve("formal-snapshot-config.json"),
            "{\"schemaVersion\":\"BIM_LW2_FORMAL_SNAPSHOT_CONFIG_V1\"}"
        );
        String formalConfigSha256 = sha256(formalConfig);
        String formalConfigPathSha256 = sha256(
            formalConfig.toString().getBytes(StandardCharsets.UTF_8)
        );
        Path formalStateRoot = Files.createDirectory(
            formalStateUserParent.resolve(runId)
        );
        Files.setPosixFilePermissions(
            formalStateRoot, PosixFilePermissions.fromString("rwx------")
        );
        clearAcl(formalStateRoot);
        long formalStateRootDevice = unixIdentity(formalStateRoot, "unix:dev");
        long formalStateRootInode = unixIdentity(formalStateRoot, "unix:ino");
        String formalStateRootPathSha256 = sha256(
            formalStateRoot.toString().getBytes(StandardCharsets.UTF_8)
        );
        Path formalGuard = ownedExecutable(
            evidenceRoot.resolve("check-bim-lw2-formal-zero-change.sh"),
            "#!/bin/bash -p\nexit 0\n"
        );
        String formalGuardSha256 = sha256(formalGuard);
        String formalGuardPathSha256 = sha256(
            formalGuard.toString().getBytes(StandardCharsets.UTF_8)
        );
        long formalGuardDevice = unixIdentity(formalGuard, "unix:dev");
        long formalGuardInode = unixIdentity(formalGuard, "unix:ino");
        Path formalSnapshotHelper = ownedReadonlySource(
            evidenceRoot.resolve("bim-lw2-formal-readonly-snapshot.py"),
            "raise SystemExit(0)\n"
        );
        String formalSnapshotHelperSha256 = sha256(formalSnapshotHelper);
        String formalSnapshotHelperPathSha256 = sha256(
            formalSnapshotHelper.toString().getBytes(StandardCharsets.UTF_8)
        );
        long formalSnapshotHelperDevice = unixIdentity(
            formalSnapshotHelper, "unix:dev"
        );
        long formalSnapshotHelperInode = unixIdentity(
            formalSnapshotHelper, "unix:ino"
        );
        ExecutableIdentity canaryExecutor = executableIdentity(
            ownedImmutableExecutable(
                evidenceRoot.resolve("bim-lw2-e1-canary-executor"),
                "#!/bin/sh\nexit 0\n"
            )
        );
        ExecutableIdentity prebuiltTestRunner = executableIdentity(
            ownedImmutableExecutable(
                evidenceRoot.resolve("bim-lw2-e1-two-ifc-test-runner"),
                "#!/bin/sh\nexit 0\n"
            )
        );
        String e0RunId = "e0" + runId.substring(2);
        String e0 = e0Receipt(e0RunId);
        Path e0Path = privateFile(evidenceRoot.resolve("e0.json"), e0);
        String e0Sha = sha256(e0Path);

        String expiresAt = issuedAt.plusSeconds(600).toString();
        String iamUnsigned = "{\"schemaVersion\":\"BIM_LW2_FORMAL_IAM_ATTESTATION_V1\","
            + "\"status\":\"PASS\",\"runId\":\"" + runId + "\","
            + "\"principalSha256\":\"" + PRINCIPAL_SHA + "\","
            + "\"bucketScopeSha256\":\"" + BUCKET_SCOPE_SHA + "\","
            + "\"expiresAt\":\"" + expiresAt + "\","
            + "\"signatureVerified\":true,"
            + "\"credentialClaimSource\":\"MAIN_AGENT_SIGNED_ISSUER_RECEIPT\","
            + "\"privilegeCoverage\":\"ISSUER_ATTESTED_READ_ONLY\","
            + "\"allowedActions\":[\"s3:GetObject\",\"s3:ListBucket\"],"
            + "\"writeAllowed\":false,\"deleteAllowed\":false,"
            + "\"adminAllowed\":false}";
        Path iamPath = privateFile(
            evidenceRoot.resolve("iam.json"), signed(iamUnsigned)
        );
        String iamSha = sha256(iamPath);

        String authorizationUnsigned =
            "{\"schemaVersion\":\"BIM_LW2_E1_TWO_IFC_AUTHORIZATION_V2\","
            + "\"component\":\"E1_TWO_IFC_REGENERATION\","
            + "\"status\":\"PASS\",\"authorized\":true,"
            + "\"releaseState\":\"NOT_RELEASED\","
            + "\"runId\":\"" + runId + "\",\"gitHead\":\"" + GIT_SHA + "\","
            + "\"e0RunId\":\"" + e0RunId + "\","
            + "\"e0GitHead\":\"" + E0_GIT_SHA + "\","
            + "\"e0ReceiptSha256\":\"" + e0Sha + "\","
            + "\"formalSnapshotConfigPathSha256\":\""
            + formalConfigPathSha256 + "\","
            + "\"formalSnapshotConfigSha256\":\""
            + formalConfigSha256 + "\","
            + "\"formalStateRootPathSha256\":\""
            + formalStateRootPathSha256 + "\","
            + "\"formalStateRootDevice\":" + formalStateRootDevice + ","
            + "\"formalStateRootInode\":" + formalStateRootInode + ","
            + "\"formalGuardPathSha256\":\""
            + formalGuardPathSha256 + "\","
            + "\"formalGuardSha256\":\"" + formalGuardSha256 + "\","
            + "\"formalGuardDevice\":" + formalGuardDevice + ","
            + "\"formalGuardInode\":" + formalGuardInode + ","
            + "\"formalSnapshotHelperPathSha256\":\""
            + formalSnapshotHelperPathSha256 + "\","
            + "\"formalSnapshotHelperSha256\":\""
            + formalSnapshotHelperSha256 + "\","
            + "\"formalSnapshotHelperDevice\":"
            + formalSnapshotHelperDevice + ","
            + "\"formalSnapshotHelperInode\":"
            + formalSnapshotHelperInode + ","
            + executableFields("canaryExecutor", canaryExecutor)
            + executableFields("prebuiltTestRunner", prebuiltTestRunner)
            + "\"projectId\":505,\"sources\":["
            + "{\"fileId\":18497,\"objectVersionId\":11458,"
            + "\"checksum\":\"" + SOURCE_ONE_SHA + "\",\"sizeBytes\":123456},"
            + "{\"fileId\":18498,\"objectVersionId\":11459,"
            + "\"checksum\":\"" + SOURCE_TWO_SHA + "\",\"sizeBytes\":654321}],"
            + "\"issuedAt\":\"" + issuedAt + "\","
            + "\"expiresAt\":\"" + expiresAt + "\","
            + "\"authorizationNonce\":\"" + nonce + "\","
            + "\"signedIamReceiptSha256\":\"" + iamSha + "\","
            + "\"stsPrincipalSha256\":\"" + PRINCIPAL_SHA + "\","
            + "\"bucketScopeSha256\":\"" + BUCKET_SCOPE_SHA + "\","
            + "\"allowedActions\":[\"s3:GetObject\",\"s3:ListBucket\"],"
            + "\"deniedActions\":[\"s3:PutObject\",\"s3:DeleteObject\",\"s3:Admin\"]}";
        Path authorizationPath = privateFile(
            evidenceRoot.resolve("authorization.json"), signed(authorizationUnsigned)
        );
        return new Evidence(
            runId,
            authorizationPath,
            sha256(authorizationPath),
            iamPath,
            iamSha,
            e0Path,
            e0Sha,
            formalConfig,
            formalConfigSha256,
            formalConfigPathSha256,
            formalStateRoot,
            formalStateRootPathSha256,
            formalStateRootDevice,
            formalStateRootInode,
            formalGuard,
            formalGuardPathSha256,
            formalGuardSha256,
            formalGuardDevice,
            formalGuardInode,
            formalSnapshotHelper,
            formalSnapshotHelperPathSha256,
            formalSnapshotHelperSha256,
            formalSnapshotHelperDevice,
            formalSnapshotHelperInode,
            canaryExecutor,
            prebuiltTestRunner
        );
    }

    private String signed(String unsignedJson) throws Exception {
        String digest = sha256(unsignedJson.getBytes(StandardCharsets.UTF_8));
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(issuer.getPrivate());
        signer.update(unsignedJson.getBytes(StandardCharsets.UTF_8));
        String signature = Base64.getEncoder().encodeToString(signer.sign());
        return unsignedJson.substring(0, unsignedJson.length() - 1)
            + ",\"issuerSeal\":{\"keyId\":\"" + KEY_ID + "\","
            + "\"algorithm\":\"RSA-SHA256\","
            + "\"signedPayloadSha256\":\"" + digest + "\","
            + "\"signatureBase64\":\"" + signature + "\"}}";
    }

    private Evidence replaceSignedIam(
        Evidence evidence,
        String stem,
        UnaryOperator<String> transformation
    ) throws Exception {
        String iamUnsigned = transformation.apply(
            removeIssuerSeal(Files.readString(evidence.iam()))
        );
        Path iam = privateFile(
            evidence.iam().getParent().resolve(stem + ".json"),
            signed(iamUnsigned)
        );
        String iamSha256 = sha256(iam);
        String authorizationUnsigned = removeIssuerSeal(
            Files.readString(evidence.authorization())
        ).replace(evidence.iamSha256(), iamSha256);
        Path authorization = privateFile(
            evidence.authorization().getParent().resolve(
                stem + "-authorization.json"
            ),
            signed(authorizationUnsigned)
        );
        return new Evidence(
            evidence.runId(),
            authorization,
            sha256(authorization),
            iam,
            iamSha256,
            evidence.e0(),
            evidence.e0Sha256(),
            evidence.formalConfig(),
            evidence.formalConfigSha256(),
            evidence.formalConfigPathSha256(),
            evidence.formalStateRoot(),
            evidence.formalStateRootPathSha256(),
            evidence.formalStateRootDevice(),
            evidence.formalStateRootInode(),
            evidence.formalGuard(),
            evidence.formalGuardPathSha256(),
            evidence.formalGuardSha256(),
            evidence.formalGuardDevice(),
            evidence.formalGuardInode(),
            evidence.formalSnapshotHelper(),
            evidence.formalSnapshotHelperPathSha256(),
            evidence.formalSnapshotHelperSha256(),
            evidence.formalSnapshotHelperDevice(),
            evidence.formalSnapshotHelperInode(),
            evidence.canaryExecutor(),
            evidence.prebuiltTestRunner()
        );
    }

    private Evidence replaceSignedAuthorization(
        Evidence evidence,
        String filename,
        UnaryOperator<String> transformation
    ) throws Exception {
        String unsigned = transformation.apply(
            removeIssuerSeal(Files.readString(evidence.authorization()))
        );
        Path authorization = privateFile(
            evidence.authorization().getParent().resolve(filename),
            signed(unsigned)
        );
        return evidence.withAuthorization(
            authorization, sha256(authorization)
        );
    }

    private static String removeIssuerSeal(String payload) {
        int seal = payload.lastIndexOf(",\"issuerSeal\":");
        assertThat(seal).isPositive();
        return payload.substring(0, seal) + "}";
    }

    private String e0Receipt(String runId) {
        return "{\"cleanup\":\"PASS\",\"component\":\"E0_V82_V83_MYSQL\","
            + "\"dockerDaemonId\":\"daemon-e0\","
            + "\"dockerDaemonSessionSha256\":\"" + "1".repeat(64) + "\","
            + "\"dockerSocketIdentitySha256\":\"" + "2".repeat(64) + "\","
            + "\"eligible\":false,\"failCount\":0,\"finalSummary\":false,"
            + "\"formalEnvironmentConnected\":false,\"gitHead\":\""
            + E0_GIT_SHA + "\",\"mavenExitCode\":\"0\","
            + "\"mavenImage\":{\"id\":\"sha256:" + "3".repeat(64)
            + "\",\"repoDigest\":\"maven@sha256:" + "4".repeat(64) + "\"},"
            + "\"mysqlImage\":{\"id\":\"sha256:" + "5".repeat(64)
            + "\",\"repoDigest\":\"mysql@sha256:" + "6".repeat(64) + "\"},"
            + "\"passCount\":8,\"phase\":\"combined\","
            + "\"releaseState\":\"NOT_RELEASED\",\"runId\":\"" + runId + "\","
            + "\"schemaVersion\":\"BIM_LW2_V82_V83_MYSQL_COMPONENT_RECEIPT_V1\","
            + "\"scriptSha256\":\"" + "9".repeat(64) + "\","
            + "\"stageEligible\":false,\"status\":\"COMPONENT_PASS\","
            + "\"testOnly\":false,\"tests\":{\"contract\":2,"
            + "\"legacyDirectoryV82\":2,\"migration\":2,\"workerIsolation\":2},"
            + "\"trust\":{\"issuerKeyIdentitySha256\":\"" + "a".repeat(64)
            + "\",\"issuerKeyPath\":\"" + issuerPublicKey
            + "\",\"issuerKeySha256\":\"" + issuerPublicKeySha256
            + "\"},\"wrapperReceipts\":{"
            + "\"authorization\":{\"consumptionHelperIdentitySha256\":\""
            + "c".repeat(64) + "\",\"consumptionHelperPath\":\"/usr/local/"
            + "libexec/zhuoyu/bim-lw2-e0-consume-authorization\","
            + "\"consumptionHelperSha256\":\"" + "d".repeat(64) + "\","
            + "\"consumptionLedgerIdentitySha256\":\"" + "e".repeat(64) + "\","
            + "\"consumptionMarkerIdentitySha256\":\"" + "f".repeat(64) + "\","
            + "\"consumptionReceiptSha256\":\"" + "0".repeat(64) + "\","
            + "\"expiresAt\":\"2026-08-06T23:59:59Z\","
            + "\"issuedAt\":\"2026-08-06T23:45:00Z\","
            + "\"nonceSha256\":\"" + "1".repeat(64) + "\","
            + "\"sha256\":\"" + "2".repeat(64) + "\"},"
            + "\"iam\":{\"sha256\":\"" + "3".repeat(64) + "\"},"
            + "\"nativeLaunch\":{\"componentScriptIdentitySha256\":\""
            + "4".repeat(64) + "\",\"launcherIdentitySha256\":\""
            + "5".repeat(64) + "\",\"receiptIdentitySha256\":\""
            + "6".repeat(64) + "\",\"receiptSha256\":\"" + "7".repeat(64)
            + "\"},\"toolchain\":{\"sha256\":\"" + "8".repeat(64)
            + "\"}}}";
    }

    @Test
    void compilerEnvironmentPollutionCannotChangeBuildOutput()
        throws Exception {
        temporaryDirectory = Files.createTempDirectory(
            Path.of("/private/tmp"), "bim-lw2-e1-helper-build-"
        );
        Files.setPosixFilePermissions(
            temporaryDirectory, PosixFilePermissions.fromString("rwx------")
        );
        clearAcl(temporaryDirectory);
        Path attackerWritableTmp = privateDirectory(
            "attacker-writable-compiler-tmp"
        );
        Files.setPosixFilePermissions(
            attackerWritableTmp,
            PosixFilePermissions.fromString("rwxrwxrwx")
        );
        Path missingCallerTmp = temporaryDirectory.resolve(
            "missing-caller-compiler-tmp"
        );
        Path cleanHelper = temporaryDirectory.resolve("clean-helper");
        Path pollutedHelper = temporaryDirectory.resolve("polluted-helper");

        Result clean = buildUnconfigured(
            cleanHelper, attackerWritableTmp, java.util.Map.of()
        );
        Result polluted = buildUnconfigured(
            pollutedHelper, missingCallerTmp, compilerPollution()
        );

        assertThat(clean.exitCode()).as(clean.output()).isZero();
        assertThat(polluted.exitCode()).as(polluted.output()).isZero();
        assertThat(clean.output()).isEmpty();
        assertThat(polluted.output()).isEqualTo(clean.output());
        assertThat(cleanHelper).isExecutable();
        assertThat(pollutedHelper).isExecutable();
        Result cleanProbe = runUnconfigured(cleanHelper);
        Result pollutedProbe = runUnconfigured(pollutedHelper);
        assertThat(cleanProbe.exitCode()).isNotZero();
        assertThat(pollutedProbe.exitCode()).isEqualTo(cleanProbe.exitCode());
        assertThat(pollutedProbe.output()).isEqualTo(cleanProbe.output());
        try (var entries = Files.list(attackerWritableTmp)) {
            assertThat(entries).isEmpty();
        }
        assertThat(missingCallerTmp).doesNotExist();

        String buildSource = Files.readString(BUILD);
        assertThat(buildSource.split("/usr/bin/env -i", -1).length - 1)
            .isEqualTo(2);
        assertThat(buildSource)
            .contains("/usr/bin/mktemp -d /tmp/")
            .contains("${EUID}:700")
            .contains("PATH=\"${FIXED_PATH}\"")
            .contains("TMPDIR=\"${COMPILER_TMPDIR}\"")
            .contains("/usr/bin/clang")
            .doesNotContain("${TMPDIR:-/tmp}")
            .doesNotContain("CLANG_TMPDIR");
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

    private static Result buildUnconfigured(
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
        return finish(process);
    }

    private static Result runUnconfigured(Path helper) throws Exception {
        return finish(new ProcessBuilder(
            helper.toString(), "--consume-v1"
        ).redirectErrorStream(true).start());
    }

    private Path buildHelper() throws Exception {
        Path helper = temporaryDirectory.resolve("helper-" + System.nanoTime());
        Process build = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(),
            helper.toString(), issuerPublicKey.toString(),
            issuerPublicKeySha256, KEY_ID, formalStateAnchor.toString()
        ).redirectErrorStream(true).start();
        Result result = finish(build);
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).isEmpty();
        return helper;
    }

    private Path buildUnconfiguredHelper() throws Exception {
        Path helper = temporaryDirectory.resolve(
            "unconfigured-helper-" + System.nanoTime()
        );
        Process build = new ProcessBuilder(
            "/bin/bash", "-p", BUILD.toAbsolutePath().toString(), helper.toString()
        ).redirectErrorStream(true).start();
        Result result = finish(build);
        assertThat(result.exitCode()).as(result.output()).isZero();
        return helper;
    }

    private Path privateDirectory(String name) throws Exception {
        Path directory = Files.createDirectory(temporaryDirectory.resolve(name));
        Files.setPosixFilePermissions(
            directory, PosixFilePermissions.fromString("rwx------")
        );
        clearAcl(directory);
        return directory;
    }

    private Path privateFile(String name, String content) throws Exception {
        return privateFile(temporaryDirectory.resolve(name), content);
    }

    private static Path privateFile(Path path, String content) throws Exception {
        Files.writeString(path, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(
            path, PosixFilePermissions.fromString("r--------")
        );
        clearAcl(path);
        return path.toRealPath();
    }

    private static Path privateMutableFile(Path path, String content)
        throws Exception {
        Files.writeString(path, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(
            path, PosixFilePermissions.fromString("rw-------")
        );
        clearAcl(path);
        return path.toRealPath();
    }

    private static Path ownedExecutable(Path path, String content)
        throws Exception {
        Files.writeString(path, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(
            path, PosixFilePermissions.fromString("rwxr-xr-x")
        );
        clearAcl(path);
        return path.toRealPath();
    }

    private static Path ownedImmutableExecutable(Path path, String content)
        throws Exception {
        Files.writeString(path, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(
            path, PosixFilePermissions.fromString("r-xr-xr-x")
        );
        clearAcl(path);
        return path.toRealPath();
    }

    private static Path ownedReadonlySource(Path path, String content)
        throws Exception {
        Files.writeString(path, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(
            path, PosixFilePermissions.fromString("rw-r--r--")
        );
        clearAcl(path);
        return path.toRealPath();
    }

    private static long unixIdentity(Path path, String attribute)
        throws Exception {
        return ((Number) Files.getAttribute(path, attribute)).longValue();
    }

    private static void clearAcl(Path path) throws Exception {
        if (!System.getProperty("os.name").toLowerCase().contains("mac")) {
            return;
        }
        Process process = new ProcessBuilder(
            "/bin/chmod", "-N", path.toString()
        ).redirectErrorStream(true).start();
        assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as(
            new String(
                process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
            )
        ).isZero();
    }

    private static Process start(Path helper, Path ledger) throws Exception {
        Files.setPosixFilePermissions(
            ledger, PosixFilePermissions.fromString("rwx------")
        );
        clearAcl(ledger);
        return new ProcessBuilder(
            helper.toString(), "--consume-v1", "--self-test-root",
            ledger.toRealPath().toString()
        ).redirectErrorStream(true).start();
    }

    private static void write(Process process, String request) throws Exception {
        try (OutputStream input = process.getOutputStream()) {
            input.write(request.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static Result finish(Process process) throws Exception {
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        return new Result(
            process.exitValue(),
            new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
        );
    }

    private static String request(Evidence evidence) {
        return "{\"schemaVersion\":\"BIM_LW2_E1_AUTHORIZATION_CONSUMPTION_REQUEST_V3\","
            + "\"runId\":\"" + evidence.runId() + "\",\"gitHead\":\"" + GIT_SHA + "\","
            + "\"authorizationSnapshot\":\"" + evidence.authorization() + "\","
            + "\"authorizationSha256\":\"" + evidence.authorizationSha256() + "\","
            + "\"signedIamReceiptSnapshot\":\"" + evidence.iam() + "\","
            + "\"signedIamReceiptSha256\":\"" + evidence.iamSha256() + "\","
            + "\"e0ReceiptSnapshot\":\"" + evidence.e0() + "\","
            + "\"e0ReceiptSha256\":\"" + evidence.e0Sha256() + "\","
            + "\"formalSnapshotConfig\":\"" + evidence.formalConfig() + "\","
            + "\"formalSnapshotConfigPathSha256\":\""
            + evidence.formalConfigPathSha256() + "\","
            + "\"formalSnapshotConfigSha256\":\""
            + evidence.formalConfigSha256() + "\","
            + "\"formalStateRoot\":\"" + evidence.formalStateRoot() + "\","
            + "\"formalStateRootPathSha256\":\""
            + evidence.formalStateRootPathSha256() + "\","
            + "\"formalStateRootDevice\":"
            + evidence.formalStateRootDevice() + ","
            + "\"formalStateRootInode\":"
            + evidence.formalStateRootInode() + ","
            + "\"formalGuard\":\"" + evidence.formalGuard() + "\","
            + "\"formalGuardPathSha256\":\""
            + evidence.formalGuardPathSha256() + "\","
            + "\"formalGuardSha256\":\""
            + evidence.formalGuardSha256() + "\","
            + "\"formalGuardDevice\":" + evidence.formalGuardDevice() + ","
            + "\"formalGuardInode\":" + evidence.formalGuardInode() + ","
            + "\"formalSnapshotHelper\":\""
            + evidence.formalSnapshotHelper() + "\","
            + "\"formalSnapshotHelperPathSha256\":\""
            + evidence.formalSnapshotHelperPathSha256() + "\","
            + "\"formalSnapshotHelperSha256\":\""
            + evidence.formalSnapshotHelperSha256() + "\","
            + "\"formalSnapshotHelperDevice\":"
            + evidence.formalSnapshotHelperDevice() + ","
            + "\"formalSnapshotHelperInode\":"
            + evidence.formalSnapshotHelperInode() + ","
            + executableFields("canaryExecutor", evidence.canaryExecutor())
            + executableFields(
                "prebuiltTestRunner", evidence.prebuiltTestRunner()
            )
            + "\"projectId\":505,\"sourceFileIds\":[18497,18498],"
            + "\"sourceObjectVersionIds\":[11458,11459]}\n";
    }

    private static String nonceKey(String nonce) throws Exception {
        return sha256(("BIM_LW2_E1_AUTHORIZATION_NONCE_V1\0" + nonce)
            .getBytes(StandardCharsets.US_ASCII));
    }

    private static ExecutableIdentity executableIdentity(Path path)
        throws Exception {
        return new ExecutableIdentity(
            sha256(path.toString().getBytes(StandardCharsets.UTF_8)),
            sha256(path),
            unixIdentity(path, "unix:dev"),
            unixIdentity(path, "unix:ino"),
            Files.size(path),
            unixIdentity(path, "unix:mode") & 07777L
        );
    }

    private static String executableFields(
        String prefix,
        ExecutableIdentity identity
    ) {
        return "\"" + prefix + "PathSha256\":\""
            + identity.pathSha256() + "\","
            + "\"" + prefix + "Sha256\":\"" + identity.sha256() + "\","
            + "\"" + prefix + "Device\":" + identity.device() + ","
            + "\"" + prefix + "Inode\":" + identity.inode() + ","
            + "\"" + prefix + "Size\":" + identity.size() + ","
            + "\"" + prefix + "Mode\":" + identity.mode() + ",";
    }

    private static String sha256(Path path) throws Exception {
        return sha256(Files.readAllBytes(path));
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(bytes)
        );
    }

    private record Result(int exitCode, String output) {}

    private record ExecutableIdentity(
        String pathSha256,
        String sha256,
        long device,
        long inode,
        long size,
        long mode
    ) {}

    private record Evidence(
        String runId,
        Path authorization,
        String authorizationSha256,
        Path iam,
        String iamSha256,
        Path e0,
        String e0Sha256,
        Path formalConfig,
        String formalConfigSha256,
        String formalConfigPathSha256,
        Path formalStateRoot,
        String formalStateRootPathSha256,
        long formalStateRootDevice,
        long formalStateRootInode,
        Path formalGuard,
        String formalGuardPathSha256,
        String formalGuardSha256,
        long formalGuardDevice,
        long formalGuardInode,
        Path formalSnapshotHelper,
        String formalSnapshotHelperPathSha256,
        String formalSnapshotHelperSha256,
        long formalSnapshotHelperDevice,
        long formalSnapshotHelperInode,
        ExecutableIdentity canaryExecutor,
        ExecutableIdentity prebuiltTestRunner
    ) {
        Evidence withAuthorization(Path path, String sha256) {
            return new Evidence(
                runId, path, sha256, iam, iamSha256, e0, e0Sha256,
                formalConfig, formalConfigSha256, formalConfigPathSha256,
                formalStateRoot, formalStateRootPathSha256,
                formalStateRootDevice, formalStateRootInode,
                formalGuard, formalGuardPathSha256, formalGuardSha256,
                formalGuardDevice, formalGuardInode, formalSnapshotHelper,
                formalSnapshotHelperPathSha256, formalSnapshotHelperSha256,
                formalSnapshotHelperDevice, formalSnapshotHelperInode,
                canaryExecutor, prebuiltTestRunner
            );
        }

        Evidence withIam(Path path, String sha256) {
            return new Evidence(
                runId,
                authorization,
                authorizationSha256,
                path,
                sha256,
                e0,
                e0Sha256,
                formalConfig,
                formalConfigSha256,
                formalConfigPathSha256,
                formalStateRoot,
                formalStateRootPathSha256,
                formalStateRootDevice,
                formalStateRootInode,
                formalGuard,
                formalGuardPathSha256,
                formalGuardSha256,
                formalGuardDevice,
                formalGuardInode,
                formalSnapshotHelper,
                formalSnapshotHelperPathSha256,
                formalSnapshotHelperSha256,
                formalSnapshotHelperDevice,
                formalSnapshotHelperInode,
                canaryExecutor,
                prebuiltTestRunner
            );
        }

        Evidence withE0(Path path, String sha256) {
            return new Evidence(
                runId,
                authorization,
                authorizationSha256,
                iam,
                iamSha256,
                path,
                sha256,
                formalConfig,
                formalConfigSha256,
                formalConfigPathSha256,
                formalStateRoot,
                formalStateRootPathSha256,
                formalStateRootDevice,
                formalStateRootInode,
                formalGuard,
                formalGuardPathSha256,
                formalGuardSha256,
                formalGuardDevice,
                formalGuardInode,
                formalSnapshotHelper,
                formalSnapshotHelperPathSha256,
                formalSnapshotHelperSha256,
                formalSnapshotHelperDevice,
                formalSnapshotHelperInode,
                canaryExecutor,
                prebuiltTestRunner
            );
        }
    }
}
