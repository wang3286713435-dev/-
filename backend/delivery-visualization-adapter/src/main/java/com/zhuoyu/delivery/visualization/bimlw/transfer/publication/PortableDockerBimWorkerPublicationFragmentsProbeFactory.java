package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeException;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResult;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeRuntimeException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Re-reads a remote worker's materialized {@code model.frag} through one
 * digest-pinned, networkless Docker probe before READY publication.
 */
public final class PortableDockerBimWorkerPublicationFragmentsProbeFactory
    implements BimWorkerPublicationFragmentsProbeFactory {

    static final long MAX_FRAGMENTS_BYTES = 768L * 1024 * 1024;
    static final long MAX_COMBINED_LOG_BYTES = 1024L * 1024;
    static final Duration MAX_TIMEOUT = Duration.ofMinutes(15);
    private static final int HASH_BUFFER_BYTES = 1024 * 1024;
    private static final Pattern IMAGE = Pattern.compile(
        "^[a-z0-9][a-z0-9./:_-]*@sha256:([a-f0-9]{64})$"
    );
    private static final Pattern CANDIDATE_ROOT = Pattern.compile(
        "^bim-worker-candidate-[0-9a-f]{64}$"
    );
    private static final Pattern SHA256 = Pattern.compile("^[a-f0-9]{64}$");
    private static final Set<PosixFilePermission> OWNER_RWX = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> GROUP_OR_OTHER = Set.of(
        PosixFilePermission.GROUP_READ,
        PosixFilePermission.GROUP_WRITE,
        PosixFilePermission.GROUP_EXECUTE,
        PosixFilePermission.OTHERS_READ,
        PosixFilePermission.OTHERS_WRITE,
        PosixFilePermission.OTHERS_EXECUTE
    );

    private final Path trustedPublicationRoot;
    private final Path dockerExecutable;
    private final String imageReference;
    private final String expectedWorkerBuildId;
    private final Duration timeout;
    private final PortableDockerFragmentsProbeCommandExecutor executor;
    private final BimFragmentsProbeResultParser parser;
    private final SecureRandom secureRandom;

    public PortableDockerBimWorkerPublicationFragmentsProbeFactory(
        Path trustedPublicationRoot,
        Path dockerExecutable,
        String imageReference,
        Duration timeout
    ) {
        this(
            trustedPublicationRoot,
            dockerExecutable,
            imageReference,
            timeout,
            new PortableDockerFragmentsProbeProcessRunner()
        );
    }

    PortableDockerBimWorkerPublicationFragmentsProbeFactory(
        Path trustedPublicationRoot,
        Path dockerExecutable,
        String imageReference,
        Duration timeout,
        PortableDockerFragmentsProbeCommandExecutor executor
    ) {
        this.trustedPublicationRoot = requirePrivateDirectory(
            trustedPublicationRoot,
            "BIM_LW_FRAGMENTS_PROBE_CONFIGURATION_INVALID"
        );
        this.dockerExecutable = requireExecutable(dockerExecutable);
        Matcher image = IMAGE.matcher(imageReference == null ? "" : imageReference);
        if (!image.matches()) throw configurationFailure();
        this.imageReference = imageReference;
        this.expectedWorkerBuildId = "sha256:" + image.group(1);
        this.timeout = requireTimeout(timeout);
        this.executor = Objects.requireNonNull(executor, "executor");
        this.parser = new BimFragmentsProbeResultParser();
        this.secureRandom = new SecureRandom();
    }

    @Override
    public BimArtifactSemanticValidator.FragmentsProbe create(
        Path packageRoot,
        BimWorkerAttemptAccessPort.AuthorizedAttempt attempt,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {
        BimWorkerAttemptAccessPort.AuthorizedAttempt safeAttempt =
            Objects.requireNonNull(attempt, "attempt");
        BimLwV2AttemptOwnershipProbe ownership = Objects.requireNonNull(
            ownershipProbe,
            "ownershipProbe"
        );
        ownership.assertOwned();
        Path safePackageRoot = requireCandidateRoot(packageRoot);
        StableFile model = stableFile(
            safePackageRoot.resolve("model.frag"),
            "model.frag"
        );
        String attemptIdentityDigest = attemptIdentityDigest(safeAttempt);
        ownership.assertOwned();
        return snapshot -> inspect(
            safePackageRoot,
            model,
            safeAttempt,
            attemptIdentityDigest,
            ownership,
            snapshot
        );
    }

    private BimArtifactSemanticValidator.FragmentsProbeResult inspect(
        Path packageRoot,
        StableFile expectedModel,
        BimWorkerAttemptAccessPort.AuthorizedAttempt attempt,
        String attemptIdentityDigest,
        BimLwV2AttemptOwnershipProbe ownership,
        BimArtifactSemanticValidator.FragmentsSnapshot snapshot
    ) {
        Path outputRoot = null;
        RuntimeException primary = null;
        try {
            ownership.assertOwned();
            requireCandidateRoot(packageRoot);
            StableFile model = stableFile(
                packageRoot.resolve("model.frag"),
                "model.frag"
            );
            requireSameFile(expectedModel, model);
            BimArtifactSemanticValidator.FragmentsSnapshot safeSnapshot =
                Objects.requireNonNull(snapshot, "snapshot");
            if (!SHA256.matcher(safeSnapshot.checksum()).matches()
                || safeSnapshot.sizeBytes() <= 0L
                || safeSnapshot.sizeBytes() > MAX_FRAGMENTS_BYTES) {
                throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_SNAPSHOT_INVALID");
            }
            StableFile snapshotFile = stableFile(
                safeSnapshot.path(),
                null
            );
            if (model.sizeBytes() != safeSnapshot.sizeBytes()
                || snapshotFile.sizeBytes() != safeSnapshot.sizeBytes()) {
                throw runtimeFailure(
                    "BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH"
                );
            }
            String modelSha = sha256(model.path(), model, ownership);
            String snapshotSha = sha256(
                snapshotFile.path(),
                snapshotFile,
                ownership
            );
            if (!constantEquals(modelSha, safeSnapshot.checksum())
                || !constantEquals(snapshotSha, safeSnapshot.checksum())) {
                throw runtimeFailure(
                    "BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH"
                );
            }
            ownership.assertOwned();
            String randomSuffix = randomSuffix();
            outputRoot = createPrivateOutputRoot(
                attemptIdentityDigest,
                randomSuffix
            );
            Path resultDirectory = createPrivateResultDirectory(outputRoot);
            Path resultPath = resultDirectory.resolve("result.json");
            PortableDockerFragmentsProbeCommand command = command(
                snapshotFile.path(),
                outputRoot,
                resultPath,
                attempt,
                attemptIdentityDigest,
                randomSuffix,
                safeSnapshot,
                ownership
            );
            ownership.assertOwned();
            executor.execute(command);
            ownership.assertOwned();
            requireSameFile(
                expectedModel,
                stableFile(packageRoot.resolve("model.frag"), "model.frag")
            );
            requireSameFile(
                snapshotFile,
                stableFile(safeSnapshot.path(), null)
            );
            String rereadSha = sha256(
                snapshotFile.path(),
                snapshotFile,
                ownership
            );
            if (!constantEquals(rereadSha, safeSnapshot.checksum())) {
                throw runtimeFailure(
                    "BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH"
                );
            }
            byte[] resultBytes = readExactResult(outputRoot, resultPath);
            BimFragmentsProbeResult parsed;
            try {
                parsed = parser.parse(
                    resultBytes,
                    safeSnapshot.checksum(),
                    safeSnapshot.sizeBytes(),
                    expectedWorkerBuildId
                );
            } catch (BimFragmentsProbeException invalid) {
                throw runtimeFailure(invalid.errorCode());
            }
            ownership.assertOwned();
            return semanticResult(parsed, attemptIdentityDigest);
        } catch (BimFragmentsProbeRuntimeException known) {
            primary = known;
            throw known;
        } catch (RuntimeException ownershipOrOther) {
            primary = ownershipOrOther;
            throw ownershipOrOther;
        } catch (Exception ignored) {
            BimFragmentsProbeRuntimeException wrapped = runtimeFailure(
                "BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID"
            );
            primary = wrapped;
            throw wrapped;
        } finally {
            try {
                cleanupOutput(outputRoot);
            } catch (BimFragmentsProbeRuntimeException cleanupFailure) {
                if (primary != null) {
                    primary.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private PortableDockerFragmentsProbeCommand command(
        Path snapshot,
        Path outputRoot,
        Path resultPath,
        BimWorkerAttemptAccessPort.AuthorizedAttempt attempt,
        String attemptIdentityDigest,
        String randomSuffix,
        BimArtifactSemanticValidator.FragmentsSnapshot expected,
        BimLwV2AttemptOwnershipProbe ownership
    ) {
        rejectUnsafeMountPath(snapshot);
        rejectUnsafeMountPath(outputRoot);
        String containerName = "zy-bim-frag-"
            + attemptIdentityDigest.substring(0, 24)
            + "-"
            + randomSuffix;
        List<String> arguments = new ArrayList<>();
        arguments.add(dockerExecutable.toString());
        arguments.addAll(List.of(
            "run",
            "--rm",
            "--name=" + containerName,
            "--pull=never",
            "--network=none",
            "--read-only",
            "--user=" + nonRootOwner(outputRoot),
            "--ipc=none",
            "--cap-drop=ALL",
            "--security-opt=no-new-privileges",
            "--pids-limit=256",
            "--cpus=4",
            "--memory=8192m",
            "--memory-swap=8192m",
            "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=2048m",
            "--ulimit=nofile=4096:4096",
            "--ulimit=fsize=4294967296:4294967296",
            "--env=HOME=/tmp",
            "--env=TMPDIR=/tmp",
            "--env=NODE_OPTIONS=--max-old-space-size=6144",
            "--label=com.zhuoyu.bim.attempt-digest=" + attemptIdentityDigest,
            "--label=com.zhuoyu.bim.attempt-id=" + attempt.attemptId(),
            "--label=com.zhuoyu.bim.job-id=" + attempt.jobId(),
            "--label=com.zhuoyu.bim.project-id=" + attempt.projectId(),
            "--mount=type=bind,src=" + snapshot
                + ",dst=/input/model.frag,readonly",
            "--mount=type=bind,src=" + outputRoot
                + ",dst=/output",
            imageReference,
            "/app/dist/src/fragments-probe-cli.js",
            "--input-root",
            "/input",
            "--input",
            "/input/model.frag",
            "--output-root",
            "/output",
            "--output",
            "/output/probe-result/result.json",
            "--expected-sha256",
            expected.checksum(),
            "--expected-size",
            Long.toString(expected.sizeBytes()),
            "--worker-build-id",
            expectedWorkerBuildId
        ));
        return new PortableDockerFragmentsProbeCommand(
            arguments,
            List.of(
                dockerExecutable.toString(),
                "rm",
                "--force",
                containerName
            ),
            outputRoot,
            resultPath,
            containerName,
            attemptIdentityDigest,
            expected.checksum(),
            expected.sizeBytes(),
            expectedWorkerBuildId,
            timeout,
            MAX_COMBINED_LOG_BYTES,
            ownership
        );
    }

    private Path requireCandidateRoot(Path candidate) {
        Path safe = Objects.requireNonNull(candidate, "packageRoot")
            .toAbsolutePath()
            .normalize();
        if (safe.getFileName() == null
            || !CANDIDATE_ROOT.matcher(safe.getFileName().toString()).matches()) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_PACKAGE_INVALID");
        }
        Path real = requirePrivateDirectory(
            safe,
            "BIM_LW_FRAGMENTS_PROBE_PACKAGE_INVALID"
        );
        if (!real.startsWith(trustedPublicationRoot)
            || real.equals(trustedPublicationRoot)
            || real.getParent() == null
            || !real.getParent().equals(trustedPublicationRoot)) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_PACKAGE_INVALID");
        }
        return real;
    }

    private Path createPrivateOutputRoot(
        String attemptIdentityDigest,
        String randomSuffix
    ) {
        Path output = trustedPublicationRoot.resolve(
            ".bim-worker-fragments-probe-"
                + attemptIdentityDigest.substring(0, 16)
                + "-"
                + randomSuffix
        ).normalize();
        if (output.getParent() == null
            || !output.getParent().equals(trustedPublicationRoot)) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        }
        try {
            try {
                Files.createDirectory(
                    output,
                    PosixFilePermissions.asFileAttribute(OWNER_RWX)
                );
            } catch (UnsupportedOperationException unsupported) {
                Files.createDirectory(output);
            }
            hardenPrivateDirectory(output);
            return requirePrivateDirectory(
                output,
                "BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID"
            );
        } catch (FileAlreadyExistsException collision) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        } catch (IOException failure) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        }
    }

    private Path createPrivateResultDirectory(Path outputRoot) {
        Path output = outputRoot.resolve("probe-result").normalize();
        if (output.getParent() == null || !output.getParent().equals(outputRoot)) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        }
        try {
            try {
                Files.createDirectory(
                    output,
                    PosixFilePermissions.asFileAttribute(OWNER_RWX)
                );
            } catch (UnsupportedOperationException unsupported) {
                Files.createDirectory(output);
            }
            hardenPrivateDirectory(output);
            return requirePrivateDirectory(
                output,
                "BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID"
            );
        } catch (FileAlreadyExistsException collision) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        } catch (IOException failure) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        }
    }

    private static String nonRootOwner(Path outputRoot) {
        try {
            Object raw = Files.getAttribute(
                outputRoot,
                "unix:uid",
                LinkOption.NOFOLLOW_LINKS
            );
            if (!(raw instanceof Number owner)) {
                throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
            }
            long uid = owner.longValue();
            if (uid <= 0L || uid > Integer.MAX_VALUE) {
                throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
            }
            return uid + ":" + uid;
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        }
    }

    private byte[] readExactResult(Path outputRoot, Path resultPath) {
        try {
            Path safeOutput = requirePrivateDirectory(
                outputRoot,
                "BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID"
            );
            if (safeOutput.getParent() == null
                || !safeOutput.getParent().equals(trustedPublicationRoot)) {
                throw resultFailure();
            }
            Path resultDirectory = exactDirectory(
                safeOutput.resolve("probe-result")
            );
            if (!resultDirectory.getParent().equals(safeOutput)) throw resultFailure();
            StableFile result = stableFile(resultPath, "result.json");
            if (!result.path().getParent().equals(resultDirectory)
                || result.sizeBytes() <= 0L
                || result.sizeBytes() > BimFragmentsProbeResultParser.MAX_RESULT_BYTES
                || !onlyEntry(safeOutput, "probe-result")
                || !onlyEntry(resultDirectory, "result.json")) {
                throw resultFailure();
            }
            byte[] bytes;
            try (FileChannel channel = FileChannel.open(
                result.path(),
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS
            )) {
                ByteArrayOutputStream output = new ByteArrayOutputStream(
                    Math.toIntExact(result.sizeBytes())
                );
                ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
                long total = 0L;
                int read;
                while ((read = channel.read(buffer)) != -1) {
                    if (read == 0) continue;
                    total = Math.addExact(total, read);
                    if (total > result.sizeBytes()
                        || total > BimFragmentsProbeResultParser.MAX_RESULT_BYTES) {
                        throw resultFailure();
                    }
                    output.write(buffer.array(), 0, read);
                    buffer.clear();
                }
                bytes = output.toByteArray();
            }
            requireSameFile(result, stableFile(resultPath, "result.json"));
            if (bytes.length != result.sizeBytes()) throw resultFailure();
            return bytes;
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw resultFailure();
        }
    }

    private static BimArtifactSemanticValidator.FragmentsProbeResult
    semanticResult(BimFragmentsProbeResult result, String attemptDigest) {
        Set<BimArtifactSemanticValidator.ComponentIdentity> components =
            result.components().stream()
                .map(component ->
                    new BimArtifactSemanticValidator.ComponentIdentity(
                        component.localId(),
                        component.sourceStableId(),
                        component.ifcClass()
                    )
                )
                .collect(Collectors.toUnmodifiableSet());
        return new BimArtifactSemanticValidator.FragmentsProbeResult(
            components,
            result.triangleCount(),
            new BimArtifactSemanticValidator.Bounds(
                vector(result.bounds().minimum()),
                vector(result.bounds().maximum())
            ),
            result.inputSha256(),
            result.inputSizeBytes(),
            Map.of(
                "probeSchemaVersion", result.schemaVersion(),
                "workerBuildId", result.workerBuildId(),
                "safeMetadataSchemaVersion", "bim-lw-safe-metadata-evidence/1",
                "safeMetadataScanned", Boolean.toString(
                    result.safeMetadataEvidence()
                ),
                "attemptBindingDigest", attemptDigest
            )
        );
    }

    private static BimArtifactSemanticValidator.Vector3 vector(
        BimFragmentsProbeResult.Vector3 value
    ) {
        return new BimArtifactSemanticValidator.Vector3(
            value.x(),
            value.y(),
            value.z()
        );
    }

    private static String sha256(
        Path path,
        StableFile expected,
        BimLwV2AttemptOwnershipProbe ownership
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long total = 0L;
            try (FileChannel input = FileChannel.open(
                path,
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS
            )) {
                ByteBuffer buffer = ByteBuffer.allocate(HASH_BUFFER_BYTES);
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (read == 0) continue;
                    total = Math.addExact(total, read);
                    if (total > expected.sizeBytes()) {
                        throw runtimeFailure(
                            "BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH"
                        );
                    }
                    digest.update(buffer.array(), 0, read);
                    buffer.clear();
                    ownership.assertOwned();
                }
            }
            if (total != expected.sizeBytes()) {
                throw runtimeFailure(
                    "BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH"
                );
            }
            requireSameFile(expected, stableFile(path, null));
            return HexFormat.of().formatHex(digest.digest());
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (RuntimeException ownershipFailure) {
            throw ownershipFailure;
        } catch (IOException | NoSuchAlgorithmException ignored) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH");
        }
    }

    private static StableFile stableFile(Path value, String requiredName) {
        try {
            Path normalized = Objects.requireNonNull(value, "path")
                .toAbsolutePath()
                .normalize();
            BasicFileAttributes attributes = Files.readAttributes(
                normalized,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isRegularFile()
                || attributes.isSymbolicLink()
                || attributes.fileKey() == null
                || attributes.size() <= 0L
                || attributes.size() > Math.max(
                    MAX_FRAGMENTS_BYTES,
                    BimFragmentsProbeResultParser.MAX_RESULT_BYTES
                )) {
                throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_PATH_INVALID");
            }
            Path real = normalized.toRealPath();
            if (requiredName != null
                    && (real.getFileName() == null
                        || !requiredName.equals(real.getFileName().toString()))) {
                throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_PATH_INVALID");
            }
            return new StableFile(
                real,
                attributes.fileKey(),
                attributes.size(),
                attributes.lastModifiedTime().toMillis()
            );
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_PATH_INVALID");
        }
    }

    private static void requireSameFile(StableFile expected, StableFile actual) {
        if (!expected.path().equals(actual.path())
            || !expected.fileKey().equals(actual.fileKey())
            || expected.sizeBytes() != actual.sizeBytes()
            || expected.lastModifiedMillis() != actual.lastModifiedMillis()) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_PATH_DRIFT");
        }
    }

    private static Path requirePrivateDirectory(Path value, String errorCode) {
        try {
            Path normalized = Objects.requireNonNull(value, "directory")
                .toAbsolutePath()
                .normalize();
            BasicFileAttributes attributes = Files.readAttributes(
                normalized,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isDirectory() || attributes.isSymbolicLink()) {
                throw runtimeFailure(errorCode);
            }
            Path real = normalized.toRealPath();
            try {
                Set<PosixFilePermission> permissions =
                    Files.getPosixFilePermissions(real, LinkOption.NOFOLLOW_LINKS);
                if (permissions.stream().anyMatch(GROUP_OR_OTHER::contains)) {
                    throw runtimeFailure(errorCode);
                }
            } catch (UnsupportedOperationException ignored) {
                // macOS/Linux are POSIX; other hosts retain the no-link checks.
            }
            return real;
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw runtimeFailure(errorCode);
        }
    }

    private static Path exactDirectory(Path value) {
        try {
            Path normalized = value.toAbsolutePath().normalize();
            BasicFileAttributes attributes = Files.readAttributes(
                normalized,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isDirectory() || attributes.isSymbolicLink()) {
                throw resultFailure();
            }
            Path real = normalized.toRealPath();
            return real;
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw resultFailure();
        }
    }

    private static Path requireExecutable(Path executable) {
        try {
            if (executable == null || !executable.isAbsolute()) {
                throw configurationFailure();
            }
            Path real = executable.toRealPath();
            if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)
                || !Files.isExecutable(real)
                || unsafeToken(real.toString())) {
                throw configurationFailure();
            }
            return real;
        } catch (BimFragmentsProbeRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw configurationFailure();
        }
    }

    private static Duration requireTimeout(Duration timeout) {
        if (timeout == null
            || timeout.isZero()
            || timeout.isNegative()
            || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw configurationFailure();
        }
        return timeout;
    }

    private static void hardenPrivateDirectory(Path directory) {
        try {
            Files.setPosixFilePermissions(directory, OWNER_RWX);
        } catch (UnsupportedOperationException ignored) {
            if (!directory.toFile().setReadable(false, false)
                || !directory.toFile().setWritable(false, false)
                || !directory.toFile().setExecutable(false, false)
                || !directory.toFile().setReadable(true, true)
                || !directory.toFile().setWritable(true, true)
                || !directory.toFile().setExecutable(true, true)) {
                throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
            }
        } catch (IOException ignored) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_INVALID");
        }
    }

    private static boolean onlyEntry(Path directory, String expectedName)
        throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            var iterator = entries.iterator();
            if (!iterator.hasNext()) return false;
            Path entry = iterator.next();
            return entry.getFileName() != null
                && expectedName.equals(entry.getFileName().toString())
                && !iterator.hasNext();
        }
    }

    private static void cleanupOutput(Path outputRoot) {
        if (outputRoot == null) return;
        Path safe = outputRoot.toAbsolutePath().normalize();
        if (!safe.startsWith(trustedParent(outputRoot))
            || safe.equals(trustedParent(outputRoot))) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_CLEANUP_FAILED");
        }
        try {
            if (!Files.exists(safe, LinkOption.NOFOLLOW_LINKS)) return;
            Files.walkFileTree(safe, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(
                    Path file,
                    BasicFileAttributes attrs
                ) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(
                    Path directory,
                    IOException failure
                ) throws IOException {
                    if (failure != null) throw failure;
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_CLEANUP_FAILED");
        }
    }

    private static Path trustedParent(Path outputRoot) {
        Path parent = outputRoot.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_OUTPUT_CLEANUP_FAILED");
        }
        return parent;
    }

    private String randomSuffix() {
        byte[] random = new byte[6];
        secureRandom.nextBytes(random);
        return HexFormat.of().formatHex(random);
    }

    private static String attemptIdentityDigest(
        BimWorkerAttemptAccessPort.AuthorizedAttempt attempt
    ) {
        MessageDigest digest = sha256Digest();
        List<String> identity = List.of(
            Long.toString(attempt.attemptId()),
            Long.toString(attempt.jobId()),
            Long.toString(attempt.projectId()),
            attempt.binding().nodeId(),
            attempt.binding().attemptHandle(),
            Long.toString(attempt.binding().leaseEpoch()),
            attempt.binding().fencingTokenDigest(),
            attempt.source().sourceHandle(),
            attempt.source().projectHandle(),
            attempt.source().modelHandle(),
            attempt.source().fileHandle(),
            attempt.source().revisionHandle(),
            attempt.source().sourceBindingDigest(),
            attempt.source().format().name(),
            Long.toString(attempt.source().sizeBytes()),
            attempt.source().contentSha256(),
            attempt.source().contentType()
        );
        for (String value : identity) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            digest.update(bytes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void rejectUnsafeMountPath(Path path) {
        String value = path.toString();
        if (unsafeToken(value) || value.contains(",")) {
            throw runtimeFailure("BIM_LW_FRAGMENTS_PROBE_PATH_INVALID");
        }
    }

    private static boolean unsafeToken(String value) {
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0;
    }

    private static boolean constantEquals(String left, String right) {
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.US_ASCII),
            right.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private static BimFragmentsProbeRuntimeException configurationFailure() {
        return runtimeFailure("BIM_LW_FRAGMENTS_PROBE_CONFIGURATION_INVALID");
    }

    private static BimFragmentsProbeRuntimeException resultFailure() {
        return runtimeFailure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
    }

    private static BimFragmentsProbeRuntimeException runtimeFailure(
        String code
    ) {
        return new BimFragmentsProbeRuntimeException(code);
    }

    private record StableFile(
        Path path,
        Object fileKey,
        long sizeBytes,
        long lastModifiedMillis
    ) {
    }
}
