package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactPublicationHandoffPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactStagingPort;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Reconstructs one exact 8+1 verified remote package in a trusted local root. */
public final class RemoteVerifiedBimArtifactMaterializer {

    private static final int BUFFER_BYTES = 1024 * 1024;
    private static final Map<BimWorkerUploadContracts.UploadSlot, String>
        STANDARD_NAMES = standardNames();

    private final Path trustedRoot;
    private final BimWorkerArtifactStagingPort staging;

    public RemoteVerifiedBimArtifactMaterializer(
        Path trustedRoot,
        BimWorkerArtifactStagingPort staging
    ) {
        this.trustedRoot = requireTrustedRoot(trustedRoot);
        this.staging = Objects.requireNonNull(staging, "staging");
    }

    public MaterializedPackage materialize(
        BimWorkerArtifactPublicationHandoffPort.Candidate candidate,
        BimLwV2AttemptOwnershipProbe ownershipProbe,
        String reservationHandle
    ) {
        BimWorkerArtifactPublicationHandoffPort.Candidate safe =
            Objects.requireNonNull(candidate, "candidate");
        BimLwV2AttemptOwnershipProbe ownership = Objects.requireNonNull(
            ownershipProbe,
            "ownershipProbe"
        );
        String reservation = requireReservationHandle(reservationHandle);
        Map<BimWorkerUploadContracts.UploadSlot,
            BimWorkerArtifactStagingPort.VerifiedMember> members =
            exactMembers(safe);
        ownership.assertOwned();
        Path packageRoot = createPrivatePackageRoot(
            workspaceDigest(safe.semanticCandidateDigest(), reservation)
        );
        boolean complete = false;
        try {
            for (BimWorkerUploadContracts.UploadSlot slot
                : BimWorkerUploadContracts.UploadSlot.values()) {
                ownership.assertOwned();
                materializeMember(
                    safe,
                    members.get(slot),
                    packageRoot,
                    ownership
                );
                ownership.assertOwned();
            }
            ownership.assertOwned();
            complete = true;
            return new MaterializedPackage(packageRoot);
        } finally {
            if (!complete) {
                ownership.assertOwned();
                cleanup(packageRoot);
            }
        }
    }

    private static String requireReservationHandle(String value) {
        if (value == null
            || !value.matches("bimpubreservation_[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                "publication reservation handle is invalid"
            );
        }
        return value;
    }

    private static String workspaceDigest(
        String semanticCandidateDigest,
        String reservationHandle
    ) {
        MessageDigest digest = sha256();
        digest.update(semanticCandidateDigest.getBytes(
            java.nio.charset.StandardCharsets.US_ASCII
        ));
        digest.update((byte) '\n');
        digest.update(reservationHandle.getBytes(
            java.nio.charset.StandardCharsets.US_ASCII
        ));
        return HexFormat.of().formatHex(digest.digest());
    }

    public void cleanup(Path packageRoot) {
        if (packageRoot == null) return;
        Path safe = packageRoot.toAbsolutePath().normalize();
        if (!safe.startsWith(trustedRoot) || safe.equals(trustedRoot)) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_PACKAGE_ROOT_INVALID"
            );
        }
        requireDirectChild(trustedRoot, safe);
        if (safe.getFileName() == null
            || !safe.getFileName().toString().matches(
                "bim-worker-candidate-[0-9a-f]{64}"
            )) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_PACKAGE_ROOT_INVALID"
            );
        }
        if (!Files.exists(safe, LinkOption.NOFOLLOW_LINKS)) return;
        try {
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
        } catch (IOException failure) {
            throw BimWorkerPublicationMaterializationException.retryable(
                "BIM_WORKER_PACKAGE_CLEANUP_FAILED",
                failure
            );
        }
    }

    private void materializeMember(
        BimWorkerArtifactPublicationHandoffPort.Candidate candidate,
        BimWorkerArtifactStagingPort.VerifiedMember expected,
        Path packageRoot,
        BimLwV2AttemptOwnershipProbe ownership
        ) {
        requireStablePackageRoot(packageRoot);
        BimWorkerArtifactStagingPort.OpenVerifiedMember command =
            new BimWorkerArtifactStagingPort.OpenVerifiedMember(
                candidate.attemptId(),
                candidate.jobId(),
                candidate.batchHandle(),
                candidate.commandHandle(),
                candidate.inventoryDigest(),
                expected
            );
        try (BimWorkerArtifactStagingPort.VerifiedMemberContent opened =
            staging.openVerified(command)) {
            ownership.assertOwned();
            requireStablePackageRoot(packageRoot);
            requireExactOpened(candidate, expected, opened);
            Path destination = packageRoot.resolve(
                STANDARD_NAMES.get(expected.slot())
            ).normalize();
            requireDirectChild(packageRoot, destination);
            Path partial = packageRoot.resolve(
                "." + destination.getFileName() + ".partial"
            ).normalize();
            requireDirectChild(packageRoot, partial);
            writeVerified(
                opened.content(),
                partial,
                expected.sizeBytes(),
                expected.contentSha256(),
                ownership
            );
            ownership.assertOwned();
            requireStablePackageRoot(packageRoot);
            atomicMove(partial, destination);
            forceDirectory(packageRoot);
            requireStablePackageRoot(packageRoot);
            ownership.assertOwned();
        } catch (BimWorkerPublicationMaterializationException classified) {
            throw classified;
        } catch (IOException failure) {
            throw BimWorkerPublicationMaterializationException.retryable(
                "BIM_WORKER_VERIFIED_MEMBER_READ_FAILED",
                failure
            );
        } catch (RuntimeException failure) {
            throw failure;
        }
    }

    private static void writeVerified(
        InputStream input,
        Path partial,
        long expectedSize,
        String expectedSha256,
        BimLwV2AttemptOwnershipProbe ownership
    ) throws IOException {
        MessageDigest digest = sha256();
        long total = 0L;
        byte[] buffer = new byte[BUFFER_BYTES];
        try (FileChannel output = FileChannel.open(
            partial,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS
        )) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read == 0) continue;
                total = Math.addExact(total, read);
                if (total > expectedSize) {
                    throw BimWorkerPublicationMaterializationException.rejected(
                        "BIM_WORKER_VERIFIED_MEMBER_SIZE_MISMATCH"
                    );
                }
                digest.update(buffer, 0, read);
                ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, read);
                while (bytes.hasRemaining()) output.write(bytes);
                ownership.assertOwned();
            }
            output.force(true);
        }
        if (total != expectedSize
            || !MessageDigest.isEqual(
                HexFormat.of().formatHex(digest.digest()).getBytes(
                    java.nio.charset.StandardCharsets.US_ASCII
                ),
                expectedSha256.getBytes(
                    java.nio.charset.StandardCharsets.US_ASCII
                )
            )) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_VERIFIED_MEMBER_DIGEST_MISMATCH"
            );
        }
    }

    private static void atomicMove(Path partial, Path destination) {
        try {
            Files.move(
                partial,
                destination,
                StandardCopyOption.ATOMIC_MOVE
            );
        } catch (AtomicMoveNotSupportedException unsupported) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_ATOMIC_MOVE_UNSUPPORTED"
            );
        } catch (IOException failure) {
            throw BimWorkerPublicationMaterializationException.retryable(
                "BIM_WORKER_PACKAGE_MOVE_FAILED",
                failure
            );
        }
    }

    private static void forceDirectory(Path directory) {
        try (FileChannel channel = FileChannel.open(
            directory,
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS
        )) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException failure) {
            throw BimWorkerPublicationMaterializationException.retryable(
                "BIM_WORKER_PACKAGE_DIRECTORY_SYNC_FAILED",
                failure
            );
        }
    }

    private static void requireExactOpened(
        BimWorkerArtifactPublicationHandoffPort.Candidate candidate,
        BimWorkerArtifactStagingPort.VerifiedMember expected,
        BimWorkerArtifactStagingPort.VerifiedMemberContent opened
    ) {
        if (!candidate.batchHandle().equals(opened.batchHandle())
            || expected.slot() != opened.slot()
            || !expected.objectHandle().equals(opened.objectHandle())
            || expected.sizeBytes() != opened.sizeBytes()
            || !expected.contentSha256().equals(opened.contentSha256())
            || !expected.mimeType().equals(opened.mimeType())) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_VERIFIED_MEMBER_METADATA_MISMATCH"
            );
        }
    }

    private static Map<BimWorkerUploadContracts.UploadSlot,
        BimWorkerArtifactStagingPort.VerifiedMember> exactMembers(
        BimWorkerArtifactPublicationHandoffPort.Candidate candidate
    ) {
        BimWorkerArtifactStagingPort.VerifiedBatch batch =
            candidate.verifiedBatch();
        if (!candidate.batchHandle().equals(batch.batchHandle())
            || batch.members().size()
                != BimWorkerUploadContracts.UploadSlot.values().length) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_VERIFIED_BATCH_INVALID"
            );
        }
        EnumMap<BimWorkerUploadContracts.UploadSlot,
            BimWorkerArtifactStagingPort.VerifiedMember> bySlot =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        for (BimWorkerArtifactStagingPort.VerifiedMember member
            : batch.members()) {
            if (bySlot.putIfAbsent(member.slot(), member) != null
                || !member.slot().mimeType().equals(member.mimeType())) {
                throw BimWorkerPublicationMaterializationException.rejected(
                    "BIM_WORKER_VERIFIED_BATCH_INVALID"
                );
            }
        }
        if (!bySlot.keySet().equals(EnumSet.allOf(
            BimWorkerUploadContracts.UploadSlot.class))) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_VERIFIED_BATCH_INVALID"
            );
        }
        return Map.copyOf(bySlot);
    }

    private Path createPrivatePackageRoot(String semanticCandidateDigest) {
        try {
            if (semanticCandidateDigest == null
                || !semanticCandidateDigest.matches("[0-9a-f]{64}")) {
                throw BimWorkerPublicationMaterializationException.rejected(
                    "BIM_WORKER_PACKAGE_IDENTITY_INVALID"
                );
            }
            Path created = trustedRoot.resolve(
                "bim-worker-candidate-" + semanticCandidateDigest
            ).toAbsolutePath().normalize();
            requireDirectChild(trustedRoot, created);
            if (Files.exists(created, LinkOption.NOFOLLOW_LINKS)) {
                cleanup(created);
            }
            Files.createDirectory(created);
            if (Files.isSymbolicLink(created)
                || !Files.isDirectory(created, LinkOption.NOFOLLOW_LINKS)) {
                throw BimWorkerPublicationMaterializationException.rejected(
                    "BIM_WORKER_PACKAGE_ROOT_INVALID"
                );
            }
            harden(created);
            return created;
        } catch (BimWorkerPublicationMaterializationException classified) {
            throw classified;
        } catch (IOException failure) {
            throw BimWorkerPublicationMaterializationException.retryable(
                "BIM_WORKER_PACKAGE_ROOT_CREATE_FAILED",
                failure
            );
        }
    }

    private static Path requireTrustedRoot(Path root) {
        try {
            Path normalized = Objects.requireNonNull(root, "trustedRoot")
                .toAbsolutePath()
                .normalize();
            if (Files.isSymbolicLink(normalized)
                || !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException(
                    "trusted materialization root must be a real directory"
                );
            }
            return normalized.toRealPath();
        } catch (IOException failure) {
            throw new IllegalArgumentException(
                "trusted materialization root is unavailable",
                failure
            );
        }
    }

    private static void requireDirectChild(Path parent, Path child) {
        if (!child.startsWith(parent)
            || child.getParent() == null
            || !child.getParent().equals(parent)) {
            throw BimWorkerPublicationMaterializationException.rejected(
                "BIM_WORKER_PACKAGE_PATH_INVALID"
            );
        }
    }

    private void requireStablePackageRoot(Path packageRoot) {
        try {
            if (Files.isSymbolicLink(packageRoot)
                || !Files.isDirectory(
                    packageRoot,
                    LinkOption.NOFOLLOW_LINKS
                )
                || !packageRoot.equals(packageRoot.toRealPath())
                || !packageRoot.startsWith(trustedRoot)) {
                throw BimWorkerPublicationMaterializationException.rejected(
                    "BIM_WORKER_PACKAGE_ROOT_INVALID"
                );
            }
        } catch (BimWorkerPublicationMaterializationException classified) {
            throw classified;
        } catch (IOException failure) {
            throw BimWorkerPublicationMaterializationException.retryable(
                "BIM_WORKER_PACKAGE_ROOT_UNAVAILABLE",
                failure
            );
        }
    }

    private static void harden(Path directory) {
        try {
            Files.setPosixFilePermissions(directory, Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
            ));
        } catch (UnsupportedOperationException ignored) {
            // Windows ACLs are applied by the worker host service account.
        } catch (IOException failure) {
            throw BimWorkerPublicationMaterializationException.retryable(
                "BIM_WORKER_PACKAGE_PERMISSION_FAILED",
                failure
            );
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static Map<BimWorkerUploadContracts.UploadSlot, String>
    standardNames() {
        EnumMap<BimWorkerUploadContracts.UploadSlot, String> names =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        names.put(BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL,
            "model.frag");
        names.put(BimWorkerUploadContracts.UploadSlot.PROPERTIES,
            "properties.json");
        names.put(BimWorkerUploadContracts.UploadSlot.RELATIONS,
            "relations.json");
        names.put(BimWorkerUploadContracts.UploadSlot.COMPONENT_INDEX,
            "component-index.json");
        names.put(BimWorkerUploadContracts.UploadSlot.MODEL_METADATA,
            "model-metadata.json");
        names.put(BimWorkerUploadContracts.UploadSlot.QUALITY_REPORT,
            "quality-report.json");
        names.put(BimWorkerUploadContracts.UploadSlot.THUMBNAIL_IMAGE,
            "thumbnail.png");
        names.put(BimWorkerUploadContracts.UploadSlot.PREVIEW_IMAGE,
            "preview.png");
        names.put(BimWorkerUploadContracts.UploadSlot.CANDIDATE_MANIFEST,
            "manifest.json");
        return Map.copyOf(names);
    }

    public record MaterializedPackage(Path packageRoot) {
        public MaterializedPackage {
            packageRoot = Objects.requireNonNull(packageRoot, "packageRoot");
        }
    }
}
