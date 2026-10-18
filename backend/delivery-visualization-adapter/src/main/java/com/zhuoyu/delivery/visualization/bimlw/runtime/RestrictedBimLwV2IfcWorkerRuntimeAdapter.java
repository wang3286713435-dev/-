package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Concrete two-stage IFC runtime. It knows only private attempt-local paths and
 * immutable worker identities; database, NAS and object-store capabilities are
 * deliberately absent.
 */
public final class RestrictedBimLwV2IfcWorkerRuntimeAdapter
    implements BimLwV2IfcWorkerRuntimePort {

    private static final String EVIDENCE_ROOT_NAME = "ifc-evidence-stage";
    private static final String CANDIDATE_ROOT_NAME = "fragments-candidate-stage";
    private static final Set<String> RETRYABLE_TYPED_FAILURE_SUFFIXES = Set.of(
        "ARTIFACT_SET_EXISTS",
        "IFC_EXTERNAL_SCAN_FAILED",
        "IFC_SNAPSHOT_WRITE_FAILED"
    );

    private final IfcOpenShellEvidenceContainerCommandBuilder evidenceBuilder;
    private final BimFragmentsCandidateContainerCommandBuilder candidateBuilder;
    private final BimLwRestrictedContainerProcessRunner processRunner;
    private final BimArtifactSemanticValidator.FragmentsProbe fragmentsProbe;

    public RestrictedBimLwV2IfcWorkerRuntimeAdapter(
        IfcOpenShellEvidenceContainerCommandBuilder evidenceBuilder,
        BimFragmentsCandidateContainerCommandBuilder candidateBuilder,
        BimLwRestrictedContainerProcessRunner processRunner,
        BimArtifactSemanticValidator.FragmentsProbe fragmentsProbe
    ) {
        this.evidenceBuilder = Objects.requireNonNull(
            evidenceBuilder,
            "evidenceBuilder"
        );
        this.candidateBuilder = Objects.requireNonNull(
            candidateBuilder,
            "candidateBuilder"
        );
        this.processRunner = Objects.requireNonNull(
            processRunner,
            "processRunner"
        );
        this.fragmentsProbe = Objects.requireNonNull(
            fragmentsProbe,
            "fragmentsProbe"
        );
    }

    @Override
    public CandidateResult execute(Command command) {
        Command safe = Objects.requireNonNull(command, "command");
        OwnershipBridge ownership = new OwnershipBridge(
            safe.ownershipProbe()
        );
        Path evidenceRoot = null;
        Path candidateRoot = null;
        boolean succeeded = false;
        try {
            ownership.assertOwned();
            requireDesiredTarget(safe);
            requireExecutionScope(safe);
            AttemptPaths paths = requireAttemptPaths(safe);
            evidenceRoot = createPrivateStageRoot(
                paths.outputRoot(),
                EVIDENCE_ROOT_NAME
            );
            candidateRoot = createPrivateStageRoot(
                paths.outputRoot(),
                CANDIDATE_ROOT_NAME
            );

            BimLwRestrictedContainerCommand evidenceCommand =
                evidenceBuilder.build(
                    new IfcOpenShellEvidenceInvocation(
                        paths.attemptRoot(),
                        paths.source(),
                        evidenceRoot,
                        evidenceRoot.resolve("evidence"),
                        safe.executionScope()
                    )
                );
            requireStableLocalSource(safe);
            processRunner.run(evidenceCommand, ownership);
            ownership.assertOwned();

            BimLwRestrictedContainerCommand candidateCommand =
                candidateBuilder.build(
                    new BimFragmentsCandidateInvocation(
                        paths.attemptRoot(),
                        paths.source(),
                        evidenceCommand.outputDirectory(),
                        candidateRoot,
                        candidateRoot.resolve("candidate-package"),
                        modelIdentity(safe.modelIdentity()),
                        evidenceBuilder.imageDigest(),
                        safe.executionScope()
                    )
                );
            if (
                !Objects.equals(
                    safe.desiredTarget().workerBuildId(),
                    candidateCommand.workerIdentity().bakedWorkerBuildId()
                )
            ) {
                throw finalFailure(
                    "BIM_LW_RUNTIME_TARGET_MISMATCH",
                    null
                );
            }
            requireStableLocalSource(safe);
            processRunner.run(candidateCommand, ownership);
            ownership.assertOwned();
            succeeded = true;
            BimArtifactSemanticValidator.FragmentsProbe attemptProbe =
                fragmentsProbe instanceof BimFragmentsProbeAttemptBinder binder
                    ? binder.bind(
                        paths.attemptRoot(),
                        safe.executionScope(),
                        ownership
                    )
                    : fragmentsProbe;
            return new CandidateResult(
                candidateCommand.outputDirectory(),
                attemptProbe
            );
        } catch (BimLwV2IfcWorkerRuntimeException known) {
            throw known;
        } catch (BimLwRestrictedContainerRuntimeException restricted) {
            RuntimeException ownershipCause = ownership.lossCause();
            BimLwV2IfcWorkerRuntimeException.Disposition disposition =
                restricted.errorCode().endsWith("_LEASE_LOST")
                    ? BimLwV2IfcWorkerRuntimeException.Disposition.OWNERSHIP_LOST
                    : disposition(restricted.errorCode());
            throw new BimLwV2IfcWorkerRuntimeException(
                restricted.errorCode(),
                "BIM-LW restricted IFC runtime failed",
                disposition,
                ownershipCause == null ? restricted : ownershipCause
            );
        } catch (RuntimeException unexpected) {
            RuntimeException ownershipCause = ownership.lossCause();
            if (ownershipCause != null) {
                throw ownershipFailure(ownershipCause);
            }
            throw finalFailure("BIM_LW_RUNTIME_SCOPE_INVALID", unexpected);
        } finally {
            if (!succeeded) {
                deletePrivateStageRoot(candidateRoot);
                deletePrivateStageRoot(evidenceRoot);
                deleteEmptyOutputRoot(safe.outputRoot());
            }
        }
    }

    private void requireDesiredTarget(Command command) {
        String expectedConfigHash =
            BimLwV2OpenIfcConfigIdentity.configHash(
                evidenceBuilder.converterVersion(),
                evidenceBuilder.workerBuildId(),
                evidenceBuilder.imageDigest()
            );
        if (
            !Objects.equals(
                command.desiredTarget().converterVersion(),
                candidateBuilder.converterVersion()
            )
                || !Objects.equals(
                    command.desiredTarget().workerBuildId(),
                    candidateBuilder.workerBuildId()
                )
                || !Objects.equals(
                    command.desiredTarget().configDigest(),
                    expectedConfigHash
                )
                || !Objects.equals(
                    command.desiredTarget().providerVersion(),
                    evidenceBuilder.imageDigest()
                )
        ) {
            throw finalFailure("BIM_LW_RUNTIME_TARGET_MISMATCH", null);
        }
    }

    private static void requireExecutionScope(Command command) {
        String expected = BimLwV2ContainerExecutionScope
            .sourceBindingDigest(command.modelIdentity());
        if (!Objects.equals(
            expected,
            command.executionScope().sourceBindingDigest()
        )) {
            throw finalFailure("BIM_LW_RUNTIME_SCOPE_INVALID", null);
        }
    }

    private static void requireStableLocalSource(Command command) {
        try {
            var expected = command.localSourceIdentity();
            if (
                expected.sizeBytes() != command.modelIdentity().sourceSizeBytes()
                    || !expected.checksum().equals(
                        command.modelIdentity().sourceChecksum()
                    )
            ) {
                throw new IllegalStateException(
                    "declared and local source identities differ"
                );
            }
            Path source = command.sourcePath();
            BasicFileAttributes before = Files.readAttributes(
                source,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            Object fileKey = before.fileKey();
            if (
                before.isSymbolicLink()
                    || !before.isRegularFile()
                    || fileKey == null
                    || before.size() != expected.sizeBytes()
                    || !expected.fileKey().equals(fileKey.toString())
            ) {
                throw new IllegalStateException(
                    "local source attributes changed"
                );
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long readBytes = 0L;
            try (InputStream input = Files.newInputStream(
                source,
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS
            )) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    readBytes = Math.addExact(readBytes, read);
                    if (readBytes > expected.sizeBytes()) {
                        throw new IllegalStateException(
                            "local source size changed"
                        );
                    }
                    digest.update(buffer, 0, read);
                }
            }
            BasicFileAttributes after = Files.readAttributes(
                source,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            String checksum = HexFormat.of().formatHex(digest.digest());
            if (
                after.isSymbolicLink()
                    || !after.isRegularFile()
                    || !Objects.equals(fileKey, after.fileKey())
                    || before.size() != after.size()
                    || readBytes != expected.sizeBytes()
                    || !expected.checksum().equals(checksum)
            ) {
                throw new IllegalStateException(
                    "local source contents changed"
                );
            }
        } catch (Exception changed) {
            throw finalFailure(
                "BIM_LW_RUNTIME_SOURCE_IDENTITY_CHANGED",
                changed
            );
        }
    }

    private static AttemptPaths requireAttemptPaths(Command command) {
        try {
            Path source = command.sourcePath().toRealPath();
            Path inputRoot = source.getParent();
            Path attemptRoot = inputRoot == null ? null : inputRoot.getParent();
            BasicFileAttributes sourceAttributes = Files.readAttributes(
                command.sourcePath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            Path suppliedOutput = command.outputRoot()
                .toAbsolutePath()
                .normalize();
            Path suppliedParent = suppliedOutput.getParent();
            Path requestedOutput = suppliedParent == null
                ? suppliedOutput
                : suppliedParent.toRealPath().resolve(
                    suppliedOutput.getFileName()
                );
            if (
                attemptRoot == null
                    || sourceAttributes.isSymbolicLink()
                    || !sourceAttributes.isRegularFile()
                    || !"input".equals(inputRoot.getFileName().toString())
                    || !"source.ifc".equals(source.getFileName().toString())
                    || !requestedOutput.equals(attemptRoot.resolve("output"))
                    || Files.exists(
                        requestedOutput,
                        LinkOption.NOFOLLOW_LINKS
                    )
            ) {
                throw finalFailure("BIM_LW_RUNTIME_SCOPE_INVALID", null);
            }
            Path outputRoot = createPrivateDirectory(requestedOutput);
            return new AttemptPaths(attemptRoot, source, outputRoot);
        } catch (BimLwV2IfcWorkerRuntimeException known) {
            throw known;
        } catch (Exception failure) {
            throw finalFailure("BIM_LW_RUNTIME_SCOPE_INVALID", failure);
        }
    }

    private static Path createPrivateStageRoot(Path outputRoot, String name) {
        try {
            return createPrivateDirectory(outputRoot.resolve(name));
        } catch (Exception failure) {
            throw finalFailure("BIM_LW_RUNTIME_SCOPE_INVALID", failure);
        }
    }

    private static Path createPrivateDirectory(Path path) throws IOException {
        Path root = Files.createDirectory(path);
        try {
            Files.setPosixFilePermissions(
                root,
                Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
                )
            );
        } catch (UnsupportedOperationException ignored) {
            // Docker Desktop candidate hosts still use an unpredictable,
            // attempt-private parent. Formal Linux is POSIX and enforced.
        }
        return root;
    }

    private static String modelIdentity(
        BimLwV2IfcWorkerRuntimePort.ModelIdentity identity
    ) {
        if (
            identity.projectId() <= 0L
                || identity.modelId() <= 0L
                || identity.revisionId() <= 0L
        ) {
            throw finalFailure("BIM_LW_RUNTIME_TARGET_MISMATCH", null);
        }
        return "model-" + identity.modelId() + "-revision-" +
            identity.revisionId();
    }

    private static boolean isEmpty(Path directory) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(
            directory
        )) {
            return !entries.iterator().hasNext();
        }
    }

    private static void deletePrivateStageRoot(Path root) {
        if (root == null) return;
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                root,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (attributes.isSymbolicLink() || !attributes.isDirectory()) {
                Files.deleteIfExists(root);
                return;
            }
            Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(
                        Path file,
                        BasicFileAttributes ignored
                    ) throws IOException {
                        Files.deleteIfExists(file);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(
                        Path directory,
                        IOException failure
                    ) throws IOException {
                        if (failure != null) throw failure;
                        Files.deleteIfExists(directory);
                        return FileVisitResult.CONTINUE;
                    }
                }
            );
        } catch (Exception ignored) {
            // Failure cleanup never replaces the safe runtime error.
        }
    }

    private static void deleteEmptyOutputRoot(Path root) {
        try {
            if (
                Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                    && isEmpty(root)
            ) {
                Files.deleteIfExists(root);
            }
        } catch (Exception ignored) {
            // Failure cleanup never replaces the safe runtime error.
        }
    }

    static BimLwV2IfcWorkerRuntimeException.Disposition disposition(
        String code
    ) {
        if (
            code.endsWith("_PROCESS_FAILED")
                || code.endsWith("_TIMEOUT")
                || code.endsWith("_INTERRUPTED")
                || RETRYABLE_TYPED_FAILURE_SUFFIXES.stream().anyMatch(
                    suffix -> code.endsWith("_" + suffix)
                )
        ) {
            return BimLwV2IfcWorkerRuntimeException.Disposition.RETRYABLE;
        }
        return BimLwV2IfcWorkerRuntimeException.Disposition.FINAL;
    }

    private static BimLwV2IfcWorkerRuntimeException finalFailure(
        String code,
        Exception cause
    ) {
        RuntimeException safeCause = cause == null
            ? new IllegalStateException("restricted runtime rejected")
            : cause instanceof RuntimeException runtime
                ? runtime
                : new IllegalStateException(
                    "restricted runtime rejected",
                    cause
                );
        return new BimLwV2IfcWorkerRuntimeException(
            code,
            "BIM-LW restricted IFC runtime rejected the attempt",
            BimLwV2IfcWorkerRuntimeException.Disposition.FINAL,
            safeCause
        );
    }

    private static BimLwV2IfcWorkerRuntimeException ownershipFailure(
        RuntimeException cause
    ) {
        return new BimLwV2IfcWorkerRuntimeException(
            "BIM_LW_RUNTIME_LEASE_LOST",
            "BIM-LW attempt ownership was lost",
            BimLwV2IfcWorkerRuntimeException.Disposition.OWNERSHIP_LOST,
            cause
        );
    }

    private record AttemptPaths(
        Path attemptRoot,
        Path source,
        Path outputRoot
    ) {
    }

    private static final class OwnershipBridge
        implements BimLwRestrictedContainerOwnershipProbe {

        private final BimLwV2AttemptOwnershipProbe delegate;
        private final AtomicReference<RuntimeException> loss =
            new AtomicReference<>();

        private OwnershipBridge(BimLwV2AttemptOwnershipProbe delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean stillOwned() {
            try {
                delegate.assertOwned();
                return true;
            } catch (RuntimeException lost) {
                loss.compareAndSet(null, lost);
                return false;
            }
        }

        private void assertOwned() {
            if (!stillOwned()) throw ownershipFailure(loss.get());
        }

        private RuntimeException lossCause() {
            return loss.get();
        }
    }
}
