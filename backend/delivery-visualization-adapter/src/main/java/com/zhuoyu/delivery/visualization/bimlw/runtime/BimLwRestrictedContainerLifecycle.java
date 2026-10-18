package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Exact daemon identity and control argv for one restricted container. */
public record BimLwRestrictedContainerLifecycle(
    Path runtimeExecutable,
    BimLwContainerRuntimeKind runtimeKind,
    String containerName,
    Path cidFile,
    String executionHash,
    String launchNonce,
    String sourceBindingDigest,
    String cleanupMarkerHash,
    String purpose,
    String role,
    String expectedImageReference,
    String expectedImageDigest
) {

    public static final String EXECUTION_HASH_LABEL =
        "com.zhuoyu.bim-lw.execution-hash";
    public static final String LAUNCH_NONCE_LABEL =
        "com.zhuoyu.bim-lw.launch-nonce";
    public static final String ROLE_LABEL = "com.zhuoyu.bim-lw.role";
    public static final String PURPOSE_LABEL = "com.zhuoyu.bim-lw.purpose";
    public static final String SOURCE_BINDING_LABEL =
        "com.zhuoyu.bim-lw.source-binding-digest";
    public static final String CLEANUP_MARKER_HASH_LABEL =
        "com.zhuoyu.bim-lw.cleanup-marker-hash";
    public static final String EXPECTED_IMAGE_LABEL =
        "com.zhuoyu.bim-lw.expected-image-digest";
    static final String INSPECT_FORMAT =
        "{{.Id}}\t{{.Name}}\t{{.Config.Image}}\t"
            + "{{index .Config.Labels \"" + EXECUTION_HASH_LABEL + "\"}}\t"
            + "{{index .Config.Labels \"" + LAUNCH_NONCE_LABEL + "\"}}\t"
            + "{{index .Config.Labels \"" + ROLE_LABEL + "\"}}\t"
            + "{{index .Config.Labels \"" + PURPOSE_LABEL + "\"}}\t"
            + "{{index .Config.Labels \"" + SOURCE_BINDING_LABEL + "\"}}\t"
            + "{{index .Config.Labels \"" + CLEANUP_MARKER_HASH_LABEL + "\"}}\t"
            + "{{index .Config.Labels \"" + EXPECTED_IMAGE_LABEL + "\"}}";
    static final String ABSENCE_FORMAT = "{{.ID}}\t{{.Names}}";

    private static final Pattern CONTAINER_NAME = Pattern.compile(
        "^[a-z0-9][a-z0-9_.-]{0,127}$"
    );
    private static final Pattern ROLE = Pattern.compile(
        "^[a-z][a-z0-9-]{0,31}$"
    );
    private static final Pattern SHA_256 = Pattern.compile(
        "^sha256:[a-f0-9]{64}$"
    );
    private static final String PURPOSE = "conversion";
    private static final Set<PosixFilePermission> READ_ONLY_MARKER = Set.of(
        PosixFilePermission.OWNER_READ
    );
    private static final byte[] NAME_DOMAIN =
        "bim-lw-v2-container-name-v2".getBytes(StandardCharsets.UTF_8);

    public BimLwRestrictedContainerLifecycle {
        runtimeExecutable = Objects.requireNonNull(
            runtimeExecutable,
            "runtimeExecutable"
        ).normalize();
        runtimeKind = Objects.requireNonNull(runtimeKind, "runtimeKind");
        containerName = Objects.requireNonNull(containerName, "containerName");
        cidFile = Objects.requireNonNull(cidFile, "cidFile").normalize();
        executionHash = Objects.requireNonNull(
            executionHash,
            "executionHash"
        );
        launchNonce = Objects.requireNonNull(launchNonce, "launchNonce");
        sourceBindingDigest = Objects.requireNonNull(
            sourceBindingDigest,
            "sourceBindingDigest"
        );
        cleanupMarkerHash = Objects.requireNonNull(
            cleanupMarkerHash,
            "cleanupMarkerHash"
        );
        purpose = Objects.requireNonNull(purpose, "purpose");
        role = Objects.requireNonNull(role, "role");
        expectedImageReference = Objects.requireNonNull(
            expectedImageReference,
            "expectedImageReference"
        );
        expectedImageDigest = Objects.requireNonNull(
            expectedImageDigest,
            "expectedImageDigest"
        );
        if (
            !runtimeExecutable.isAbsolute()
                || !cidFile.isAbsolute()
                || !CONTAINER_NAME.matcher(containerName).matches()
                || !ROLE.matcher(role).matches()
                || !PURPOSE.equals(purpose)
                || !SHA_256.matcher(executionHash).matches()
                || !SHA_256.matcher(launchNonce).matches()
                || !SHA_256.matcher(sourceBindingDigest).matches()
                || !SHA_256.matcher(cleanupMarkerHash).matches()
                || !SHA_256.matcher(expectedImageDigest).matches()
                || unsafe(runtimeExecutable.toString())
                || unsafe(cidFile.toString())
                || unsafe(expectedImageReference)
        ) {
            throw new IllegalArgumentException(
                "container lifecycle identity is invalid"
            );
        }
    }

    BimLwRestrictedContainerLifecycle(
        Path runtimeExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        String containerName,
        Path cidFile,
        String executionHash,
        String launchNonce,
        String sourceBindingDigest,
        String purpose,
        String role,
        String expectedImageReference,
        String expectedImageDigest
    ) {
        this(
            runtimeExecutable,
            runtimeKind,
            containerName,
            cidFile,
            executionHash,
            launchNonce,
            sourceBindingDigest,
            sourceBindingDigest,
            purpose,
            role,
            expectedImageReference,
            expectedImageDigest
        );
    }

    BimLwRestrictedContainerLifecycle(
        Path runtimeExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        String containerName,
        Path cidFile,
        String executionHash,
        String sourceBindingDigest,
        String purpose,
        String role,
        String expectedImageReference,
        String expectedImageDigest
    ) {
        this(
            runtimeExecutable,
            runtimeKind,
            containerName,
            cidFile,
            executionHash,
            executionHash,
            sourceBindingDigest,
            sourceBindingDigest,
            purpose,
            role,
            expectedImageReference,
            expectedImageDigest
        );
    }

    static BimLwRestrictedContainerLifecycle create(
        Path runtimeExecutable,
        BimLwContainerRuntimeKind runtimeKind,
        Path attemptRoot,
        String role,
        String converterVersion,
        BimLwV2ContainerExecutionScope executionScope,
        BimLwRestrictedWorkerIdentity workerIdentity
    ) {
        try {
            Path root = Objects.requireNonNull(
                attemptRoot,
                "attemptRoot"
            ).toRealPath();
            BasicFileAttributes attributes = Files.readAttributes(
                root,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            BimLwV2ContainerExecutionScope scope = Objects.requireNonNull(
                executionScope,
                "executionScope"
            );
            BimLwRestrictedWorkerIdentity worker = Objects.requireNonNull(
                workerIdentity,
                "workerIdentity"
            );
            if (
                !attributes.isDirectory()
                    || attributes.isSymbolicLink()
                    || unsafe(converterVersion)
            ) {
                throw new IllegalArgumentException(
                    "container lifecycle root is invalid"
                );
            }
            String fingerprint = nameFingerprint(
                scope.executionId(),
                scope.launchNonce(),
                role,
                scope.sourceBindingDigest(),
                converterVersion,
                worker.imageDigest()
            );
            String name = "bim-lw-" + role + "-" + fingerprint;
            Path cidFile = root.resolve("." + name + ".cid");
            String cleanupMarkerHash = readCleanupMarkerHash(root);
            return new BimLwRestrictedContainerLifecycle(
                runtimeExecutable,
                runtimeKind,
                name,
                cidFile,
                scope.executionHash(),
                scope.launchNonce(),
                scope.sourceBindingDigest(),
                cleanupMarkerHash,
                PURPOSE,
                role,
                worker.imageReference(),
                worker.imageDigest()
            );
        } catch (RuntimeException known) {
            throw known;
        } catch (Exception failure) {
            throw new IllegalArgumentException(
                "container lifecycle identity is invalid",
                failure
            );
        }
    }

    public Map<String, String> expectedLabels() {
        return Map.of(
            EXECUTION_HASH_LABEL,
            executionHash,
            LAUNCH_NONCE_LABEL,
            launchNonce,
            ROLE_LABEL,
            role,
            PURPOSE_LABEL,
            purpose,
            SOURCE_BINDING_LABEL,
            sourceBindingDigest,
            CLEANUP_MARKER_HASH_LABEL,
            cleanupMarkerHash,
            EXPECTED_IMAGE_LABEL,
            expectedImageDigest
        );
    }

    List<String> labelArguments() {
        return List.of(
            "--label=" + EXECUTION_HASH_LABEL + "=" + executionHash,
            "--label=" + LAUNCH_NONCE_LABEL + "=" + launchNonce,
            "--label=" + ROLE_LABEL + "=" + role,
            "--label=" + PURPOSE_LABEL + "=" + purpose,
            "--label=" + SOURCE_BINDING_LABEL + "=" + sourceBindingDigest,
            "--label=" + CLEANUP_MARKER_HASH_LABEL + "=" + cleanupMarkerHash,
            "--label=" + EXPECTED_IMAGE_LABEL + "=" + expectedImageDigest
        );
    }

    static String readCleanupMarkerHash(Path root) throws Exception {
        Path marker = root.resolve(".bim-lw-cleanup");
        BasicFileAttributes before = Files.readAttributes(
            marker,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        long markerOwner = ((Number) Files.getAttribute(
            marker,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long rootOwner = ((Number) Files.getAttribute(
            root,
            "unix:uid",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        long links = ((Number) Files.getAttribute(
            marker,
            "unix:nlink",
            LinkOption.NOFOLLOW_LINKS
        )).longValue();
        if (
            before.isSymbolicLink()
                || !before.isRegularFile()
                || before.fileKey() == null
                || before.size() != 64L
                || markerOwner != rootOwner
                || links != 1L
                || !Files.getPosixFilePermissions(
                    marker,
                    LinkOption.NOFOLLOW_LINKS
                ).equals(READ_ONLY_MARKER)
        ) {
            throw new IllegalArgumentException(
                "cleanup marker identity is invalid"
            );
        }
        byte[] content = Files.readAllBytes(marker);
        BasicFileAttributes after = Files.readAttributes(
            marker,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS
        );
        String nonce = new String(content, StandardCharsets.US_ASCII);
        if (
            content.length != 64
                || !nonce.matches("[a-f0-9]{64}")
                || !Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size()
        ) {
            throw new IllegalArgumentException(
                "cleanup marker identity is invalid"
            );
        }
        return "sha256:" + HexFormat.of().formatHex(
            sha256().digest(content)
        );
    }

    List<String> inspectArguments(String exactIdOrName) {
        return List.of(
            runtimeExecutable.toString(),
            "inspect",
            "--type=container",
            "--format=" + INSPECT_FORMAT,
            exactIdOrName
        );
    }

    List<String> removalArguments(String exactContainerId) {
        return List.of(
            runtimeExecutable.toString(),
            "rm",
            "--force",
            exactContainerId
        );
    }

    List<String> idAbsenceArguments(String exactContainerId) {
        return List.of(
            runtimeExecutable.toString(),
            "ps",
            "--all",
            "--no-trunc",
            "--filter=id=" + exactContainerId,
            "--format=" + ABSENCE_FORMAT
        );
    }

    List<String> nameAbsenceArguments() {
        return List.of(
            runtimeExecutable.toString(),
            "ps",
            "--all",
            "--no-trunc",
            "--filter=name=" + containerName,
            "--format=" + ABSENCE_FORMAT
        );
    }

    List<String> markerAbsenceArguments() {
        return List.of(
            runtimeExecutable.toString(),
            "ps",
            "--all",
            "--no-trunc",
            "--filter=label=" + CLEANUP_MARKER_HASH_LABEL + "="
                + cleanupMarkerHash,
            "--format=" + ABSENCE_FORMAT
        );
    }

    private static String nameFingerprint(
        String executionId,
        String launchNonce,
        String role,
        String sourceBindingDigest,
        String converterVersion,
        String imageDigest
    ) {
        MessageDigest digest = sha256();
        update(digest, NAME_DOMAIN);
        update(digest, executionId.getBytes(StandardCharsets.UTF_8));
        update(digest, launchNonce.getBytes(StandardCharsets.UTF_8));
        update(digest, role.getBytes(StandardCharsets.UTF_8));
        update(digest, sourceBindingDigest.getBytes(StandardCharsets.UTF_8));
        update(digest, converterVersion.getBytes(StandardCharsets.UTF_8));
        update(digest, imageDigest.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void update(MessageDigest digest, byte[] bytes) {
        digest.update(
            ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array()
        );
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static boolean unsafe(String value) {
        return value == null
            || value.isBlank()
            || value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0
            || value.indexOf('\t') >= 0;
    }
}
