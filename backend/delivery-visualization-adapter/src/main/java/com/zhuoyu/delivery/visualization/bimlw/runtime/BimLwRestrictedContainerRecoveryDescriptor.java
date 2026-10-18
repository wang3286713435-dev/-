package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptRecoveryContract;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.Set;

/** Durable identity written before the runtime is allowed to start a container. */
final class BimLwRestrictedContainerRecoveryDescriptor {

    static final String ARMED_FILE_NAME =
        ".bim-lw-container-recovery-armed.v1";
    static final String QUIESCENT_FILE_NAME =
        ".bim-lw-container-recovery-quiescent.v1";
    static final String DESCRIPTOR_PREFIX =
        ".bim-lw-container-recovery-";
    static final String DESCRIPTOR_SUFFIX = ".v1";
    private static final Set<PosixFilePermission> PRIVATE_READ_ONLY = Set.of(
        PosixFilePermission.OWNER_READ
    );
    private static final Set<PosixFilePermission> PRIVATE_WRITABLE = Set.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE
    );

    private BimLwRestrictedContainerRecoveryDescriptor() {}

    static void persistBeforeLaunch(
        BimLwRestrictedContainerLifecycle lifecycle
    ) {
        Objects.requireNonNull(lifecycle, "lifecycle");
        Path root = lifecycle.cidFile().getParent();
        try {
            Path canonicalRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (
                !canonicalRoot.equals(root)
                    || Files.isSymbolicLink(canonicalRoot)
                    || !Files.isDirectory(
                        canonicalRoot,
                        LinkOption.NOFOLLOW_LINKS
                    )
                    || !lifecycle.cleanupMarkerHash().equals(
                        BimLwRestrictedContainerLifecycle
                            .readCleanupMarkerHash(canonicalRoot)
                    )
            ) {
                throw new IOException("recovery root identity changed");
            }
            requireExactFile(
                canonicalRoot,
                canonicalRoot.resolve(
                    BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
                ),
                BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
                    lifecycle.cleanupMarkerHash()
                )
            );
            invalidateQuiescent(canonicalRoot, lifecycle);
            persistExact(
                canonicalRoot,
                canonicalRoot.resolve(
                    DESCRIPTOR_PREFIX + lifecycle.role() + DESCRIPTOR_SUFFIX
                ),
                descriptorBytes(lifecycle)
            );
            // The armed file is the durable launch fence. Publish it only
            // after the exact recovery descriptor is safely on disk so an
            // interrupted pre-launch write can never look launch-capable.
            persistExact(
                canonicalRoot,
                canonicalRoot.resolve(ARMED_FILE_NAME),
                armedBytes(lifecycle)
            );
        } catch (Exception failure) {
            throw new BimLwRestrictedContainerRuntimeException(
                "BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_FAILED"
            );
        }
    }

    static void completeAfterAbsence(
        BimLwRestrictedContainerLifecycle lifecycle
    ) throws Exception {
        Objects.requireNonNull(lifecycle, "lifecycle");
        Path root = lifecycle.cidFile().getParent();
        Path canonicalRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (
            !canonicalRoot.equals(root)
                || !lifecycle.cleanupMarkerHash().equals(
                    BimLwRestrictedContainerLifecycle
                        .readCleanupMarkerHash(canonicalRoot)
                )
        ) {
            throw new IOException("recovery root identity changed");
        }
        requireExactFile(
            canonicalRoot,
            canonicalRoot.resolve(
                BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
            ),
            BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
                lifecycle.cleanupMarkerHash()
            )
        );
        requireExactFile(
            canonicalRoot,
            canonicalRoot.resolve(ARMED_FILE_NAME),
            armedBytes(lifecycle)
        );
        if (Files.exists(
            canonicalRoot.resolve(QUIESCENT_FILE_NAME),
            LinkOption.NOFOLLOW_LINKS
        )) {
            throw new IOException("quiescent evidence appeared while active");
        }
        Path descriptor = canonicalRoot.resolve(
            DESCRIPTOR_PREFIX + lifecycle.role() + DESCRIPTOR_SUFFIX
        );
        requireExactFile(
            canonicalRoot,
            descriptor,
            descriptorBytes(lifecycle)
        );
        Files.delete(descriptor);
        forceDirectory(canonicalRoot);
        if (Files.exists(descriptor, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("recovery descriptor remains");
        }
        persistExact(
            canonicalRoot,
            canonicalRoot.resolve(QUIESCENT_FILE_NAME),
            quiescentBytes(lifecycle)
        );
    }

    static void requireExactBeforeLaunch(
        BimLwRestrictedContainerLifecycle lifecycle
    ) {
        Objects.requireNonNull(lifecycle, "lifecycle");
        Path root = lifecycle.cidFile().getParent();
        try {
            Path canonicalRoot = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (
                !canonicalRoot.equals(root)
                    || Files.isSymbolicLink(canonicalRoot)
                    || !Files.isDirectory(
                        canonicalRoot,
                        LinkOption.NOFOLLOW_LINKS
                    )
                    || !Files.getPosixFilePermissions(
                        canonicalRoot,
                        LinkOption.NOFOLLOW_LINKS
                    ).equals(Set.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE
                    ))
                    || !lifecycle.cleanupMarkerHash().equals(
                        BimLwRestrictedContainerLifecycle
                            .readCleanupMarkerHash(canonicalRoot)
                    )
            ) {
                throw new IOException("recovery root identity changed");
            }
            requireExactFile(
                canonicalRoot,
                canonicalRoot.resolve(
                    BimLwV2LocalAttemptRecoveryContract.PRELAUNCH_FILE_NAME
                ),
                BimLwV2LocalAttemptRecoveryContract.prelaunchBytes(
                    lifecycle.cleanupMarkerHash()
                )
            );
            requireExactFile(
                canonicalRoot,
                canonicalRoot.resolve(ARMED_FILE_NAME),
                armedBytes(lifecycle)
            );
            requireExactFile(
                canonicalRoot,
                canonicalRoot.resolve(
                    DESCRIPTOR_PREFIX
                        + lifecycle.role()
                        + DESCRIPTOR_SUFFIX
                ),
                descriptorBytes(lifecycle)
            );
            if (Files.exists(
                canonicalRoot.resolve(QUIESCENT_FILE_NAME),
                LinkOption.NOFOLLOW_LINKS
            )) {
                throw new IOException("quiescent evidence appeared while active");
            }
        } catch (Exception failure) {
            throw new BimLwRestrictedContainerRuntimeException(
                "BIM_LW_CONTAINER_RECOVERY_DESCRIPTOR_FAILED"
            );
        }
    }

    static byte[] armedBytes(BimLwRestrictedContainerLifecycle lifecycle) {
        return ("bim-lw-container-recovery-armed-v1\n"
            + "cleanup-marker-hash=" + lifecycle.cleanupMarkerHash() + "\n")
            .getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] descriptorBytes(
        BimLwRestrictedContainerLifecycle lifecycle
    ) {
        return ("bim-lw-container-recovery-descriptor-v1\n"
            + "runtime-executable=" + lifecycle.runtimeExecutable() + "\n"
            + "runtime-kind=" + lifecycle.runtimeKind().name() + "\n"
            + "container-name=" + lifecycle.containerName() + "\n"
            + "cid-file=" + lifecycle.cidFile() + "\n"
            + "execution-hash=" + lifecycle.executionHash() + "\n"
            + "launch-nonce=" + lifecycle.launchNonce() + "\n"
            + "source-binding-digest=" + lifecycle.sourceBindingDigest() + "\n"
            + "cleanup-marker-hash=" + lifecycle.cleanupMarkerHash() + "\n"
            + "purpose=" + lifecycle.purpose() + "\n"
            + "role=" + lifecycle.role() + "\n"
            + "expected-image-reference="
                + lifecycle.expectedImageReference() + "\n"
            + "expected-image-digest="
                + lifecycle.expectedImageDigest() + "\n")
            .getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] quiescentBytes(
        BimLwRestrictedContainerLifecycle lifecycle
    ) {
        return ("bim-lw-container-recovery-quiescent-v1\n"
            + "cleanup-marker-hash=" + lifecycle.cleanupMarkerHash() + "\n")
            .getBytes(StandardCharsets.US_ASCII);
    }

    private static void invalidateQuiescent(
        Path root,
        BimLwRestrictedContainerLifecycle lifecycle
    ) throws IOException {
        Path quiescent = root.resolve(QUIESCENT_FILE_NAME);
        if (Files.exists(quiescent, LinkOption.NOFOLLOW_LINKS)) {
            requireExactFile(root, quiescent, quiescentBytes(lifecycle));
            Files.delete(quiescent);
        }
        forceDirectory(root);
        if (Files.exists(quiescent, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("quiescent evidence remains");
        }
    }

    private static void persistExact(
        Path root,
        Path target,
        byte[] expected
    ) throws IOException {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            requireExactFile(root, target, expected);
            return;
        }
        Path temporary = Files.createTempFile(
            root,
            ".bim-lw-container-recovery-",
            ".tmp",
            PosixFilePermissions.asFileAttribute(PRIVATE_WRITABLE)
        );
        boolean linked = false;
        try {
            try (FileChannel channel = FileChannel.open(
                temporary,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            )) {
                ByteBuffer content = ByteBuffer.wrap(expected);
                while (content.hasRemaining()) channel.write(content);
                channel.force(true);
            }
            Files.setPosixFilePermissions(temporary, PRIVATE_READ_ONLY);
            requireExactFile(root, temporary, expected);
            try {
                Files.createLink(target, temporary);
                linked = true;
            } catch (FileAlreadyExistsException raced) {
                requireExactFile(root, target, expected);
            }
            forceDirectory(root);
        } finally {
            Files.deleteIfExists(temporary);
            forceDirectory(root);
        }
        if (linked || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            requireExactFile(root, target, expected);
            return;
        }
        throw new IOException("recovery descriptor was not persisted");
    }

    static void requireExactFile(Path root, Path path, byte[] expected)
        throws IOException {
        if (!path.normalize().getParent().equals(root)) {
            throw new IOException("recovery evidence escaped attempt root");
        }
        BasicFileAttributes before = Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        long links = ((Number) Files.getAttribute(
            path,
            "unix:nlink",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long owner = ((Number) Files.getAttribute(
            path,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long rootOwner = ((Number) Files.getAttribute(
            root,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        if (
            before.isSymbolicLink()
                || !before.isRegularFile()
                || before.fileKey() == null
                || before.size() != expected.length
                || links != 1L
                || owner != rootOwner
                || !Files.getPosixFilePermissions(
                    path,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(PRIVATE_READ_ONLY)
        ) {
            throw new IOException("recovery evidence identity is invalid");
        }
        byte[] actual = Files.readAllBytes(path);
        BasicFileAttributes after = Files.readAttributes(
            path,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (
            !java.util.Arrays.equals(expected, actual)
                || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
        ) {
            throw new IOException("recovery evidence changed while reading");
        }
    }

    private static void forceDirectory(Path root) throws IOException {
        try (FileChannel directory = FileChannel.open(
            root,
            StandardOpenOption.READ,
            LinkOption.NOFOLLOW_LINKS
        )) {
            directory.force(true);
        }
    }
}
