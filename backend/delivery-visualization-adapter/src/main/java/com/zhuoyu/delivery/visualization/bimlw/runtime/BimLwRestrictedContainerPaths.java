package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

final class BimLwRestrictedContainerPaths {

    static final long MAX_SOURCE_BYTES = 1024L * 1024 * 1024;
    static final long MAX_EVIDENCE_FILE_BYTES = 64L * 1024 * 1024;
    static final long MAX_EVIDENCE_TOTAL_BYTES = 192L * 1024 * 1024;
    private static final Set<String> REQUIRED_IFC_EVIDENCE = Set.of(
        "manifest.json",
        "model-metadata.json",
        "component-index.json",
        "quality-report.json"
    );

    private BimLwRestrictedContainerPaths() {
    }

    static Path validateEvidenceDirectory(
        Path attemptRootValue,
        Path evidenceValue,
        BimLwRestrictedContainerStage stage
    ) {
        try {
            Path attemptRoot = realDirectory(attemptRootValue);
            Path evidence = realDirectory(evidenceValue);
            if (
                !evidence.startsWith(attemptRoot)
                    || unsafeMount(evidence)
            ) {
                throw failure(stage);
            }
            long totalBytes = 0L;
            for (String fileName : REQUIRED_IFC_EVIDENCE) {
                Path candidate = evidence.resolve(fileName);
                Path actual = realRegularFile(candidate);
                BasicFileAttributes attributes = Files.readAttributes(
                    candidate,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
                );
                if (
                    attributes.isSymbolicLink()
                        || attributes.size() <= 0L
                        || attributes.size() > MAX_EVIDENCE_FILE_BYTES
                        || !actual.getParent().equals(evidence)
                ) {
                    throw failure(stage);
                }
                totalBytes = Math.addExact(totalBytes, attributes.size());
                if (totalBytes > MAX_EVIDENCE_TOTAL_BYTES) {
                    throw failure(stage);
                }
            }
            return evidence;
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure(stage);
        }
    }

    static void requireAttemptBindPermissions(
        ValidatedOutput paths,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        BimLwRestrictedContainerStage stage
    ) {
        try {
            Path inputRoot = paths.source().getParent();
            requireOwner(paths.attemptRoot(), hostIdentity);
            requireOwner(inputRoot, hostIdentity);
            requireOwner(paths.source(), hostIdentity);
            requireOwner(paths.outputRoot(), hostIdentity);

            Set<PosixFilePermission> attempt = Files.getPosixFilePermissions(
                paths.attemptRoot(),
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attempt.equals(ownerRwx())) throw failure(stage);

            Set<PosixFilePermission> input = Files.getPosixFilePermissions(
                inputRoot,
                LinkOption.NOFOLLOW_LINKS
            );
            Set<PosixFilePermission> source = Files.getPosixFilePermissions(
                paths.source(),
                LinkOption.NOFOLLOW_LINKS
            );
            Set<PosixFilePermission> output = Files.getPosixFilePermissions(
                paths.outputRoot(),
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                groupOrOtherWritable(input)
                    || groupOrOtherWritable(source)
                    || groupOrOtherWritable(output)
                    || !input.contains(PosixFilePermission.OWNER_READ)
                    || !input.contains(PosixFilePermission.OWNER_EXECUTE)
                    || !source.contains(PosixFilePermission.OWNER_READ)
                    || !output.containsAll(ownerRwx())
            ) {
                throw failure(stage);
            }
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure(stage);
        }
    }

    static void requireEvidencePermissions(
        Path evidence,
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        BimLwRestrictedContainerStage stage
    ) {
        try {
            requireOwner(evidence, hostIdentity);
            Set<PosixFilePermission> directory = Files.getPosixFilePermissions(
                evidence,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                groupOrOtherWritable(directory)
                    || !directory.contains(PosixFilePermission.OWNER_READ)
                    || !directory.contains(PosixFilePermission.OWNER_EXECUTE)
            ) {
                throw failure(stage);
            }
            for (String name : REQUIRED_IFC_EVIDENCE) {
                Path file = evidence.resolve(name);
                requireOwner(file, hostIdentity);
                Set<PosixFilePermission> permissions =
                    Files.getPosixFilePermissions(
                        file,
                        LinkOption.NOFOLLOW_LINKS
                    );
                if (
                    groupOrOtherWritable(permissions)
                        || !permissions.contains(PosixFilePermission.OWNER_READ)
                ) {
                    throw failure(stage);
                }
            }
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure(stage);
        }
    }

    private static void requireOwner(
        Path path,
        BimFragmentsProbeHostRuntimeIdentity identity
    ) throws IOException {
        long uid = ((Number) Files.getAttribute(
            path,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long gid = ((Number) Files.getAttribute(
            path,
            "unix:gid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        if (
            uid == 0L
                || uid != identity.effectiveUserId()
                || gid != identity.effectiveGroupId()
        ) {
            throw new IOException("attempt ownership mismatch");
        }
    }

    private static Set<PosixFilePermission> ownerRwx() {
        return Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
        );
    }

    private static boolean groupOrOtherWritable(
        Set<PosixFilePermission> permissions
    ) {
        return permissions.contains(PosixFilePermission.GROUP_WRITE)
            || permissions.contains(PosixFilePermission.OTHERS_WRITE);
    }

    static ValidatedOutput validateNewOutput(
        Path attemptRootValue,
        Path sourceValue,
        Path outputRootValue,
        Path outputValue,
        BimLwRestrictedContainerStage stage
    ) {
        try {
            Path attemptRoot = realDirectory(attemptRootValue);
            Path source = realRegularFile(sourceValue);
            BasicFileAttributes sourceAttributes = Files.readAttributes(
                sourceValue,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                sourceAttributes.isSymbolicLink()
                    || !source.startsWith(attemptRoot)
                    || !source.getFileName().toString().equals("source.ifc")
                    || !source.getParent().getFileName().toString().equals(
                        "input"
                    )
                    || !source.getParent().getParent().equals(attemptRoot)
                    || sourceAttributes.size() <= 0L
                    || sourceAttributes.size() > MAX_SOURCE_BYTES
            ) {
                throw failure(stage);
            }
            Path outputRoot = realDirectory(outputRootValue);
            if (
                !outputRoot.startsWith(attemptRoot)
                    || !isEmptyDirectory(outputRoot)
            ) {
                throw failure(stage);
            }
            Path suppliedOutput = outputValue.toAbsolutePath().normalize();
            Path suppliedParent = suppliedOutput.getParent().toRealPath();
            Path output = outputRoot.resolve(suppliedOutput.getFileName());
            if (
                !suppliedParent.equals(outputRoot)
                    || Files.exists(output, LinkOption.NOFOLLOW_LINKS)
                    || unsafeMount(source)
                    || unsafeMount(outputRoot)
            ) {
                throw failure(stage);
            }
            return new ValidatedOutput(
                attemptRoot,
                source,
                outputRoot,
                output
            );
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure(stage);
        }
    }

    private static Path realDirectory(Path value) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
            value,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (!attributes.isDirectory() || attributes.isSymbolicLink()) {
            throw new IOException("not a safe directory");
        }
        return value.toRealPath();
    }

    private static Path realRegularFile(Path value) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
            value,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
            throw new IOException("not a safe file");
        }
        return value.toRealPath();
    }

    private static boolean isEmptyDirectory(Path directory) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            return !entries.iterator().hasNext();
        }
    }

    static boolean unsafeMount(Path path) {
        String value = path.toString();
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0
            || value.contains(",");
    }

    static BimLwRestrictedContainerRuntimeException failure(
        BimLwRestrictedContainerStage stage
    ) {
        return new BimLwRestrictedContainerRuntimeException(
            stage.errorCode("RUNTIME_INVALID")
        );
    }

    record ValidatedOutput(
        Path attemptRoot,
        Path source,
        Path outputRoot,
        Path outputDirectory
    ) {
    }
}
