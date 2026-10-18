package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Trusted, storage-neutral identity for one containerized conversion run.
 * Raw execution identities are never written to container labels.
 */
public record BimLwV2ContainerExecutionScope(
    String executionId,
    String launchNonce,
    String sourceBindingDigest
) {

    private static final Pattern EXECUTION_ID = Pattern.compile(
        "^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$"
    );
    private static final Pattern SHA_256 = Pattern.compile(
        "^sha256:[a-f0-9]{64}$"
    );
    private static final Pattern SOURCE_CHECKSUM = Pattern.compile(
        "^[a-f0-9]{64}$"
    );
    private static final byte[] SOURCE_DOMAIN =
        "bim-lw-v2-source-binding-v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] EXECUTION_DOMAIN =
        "bim-lw-v2-container-execution-v2".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PERSISTENT_LAUNCH_DOMAIN =
        "bim-lw-v2-persistent-launch-v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] AUTHORIZED_LAUNCH_DOMAIN =
        "bim-lw-v2-authorized-launch-v1".getBytes(StandardCharsets.UTF_8);

    public BimLwV2ContainerExecutionScope {
        executionId = Objects.requireNonNull(executionId, "executionId");
        launchNonce = Objects.requireNonNull(launchNonce, "launchNonce");
        sourceBindingDigest = Objects.requireNonNull(
            sourceBindingDigest,
            "sourceBindingDigest"
        );
        if (
            !EXECUTION_ID.matcher(executionId).matches()
                || !SHA_256.matcher(launchNonce).matches()
                || !SHA_256.matcher(sourceBindingDigest).matches()
                || unsafe(executionId)
                || unsafe(launchNonce)
                || unsafe(sourceBindingDigest)
        ) {
            throw new IllegalArgumentException(
                "container execution scope is invalid"
            );
        }
    }

    /**
     * Constructs a deterministic non-persistent scope for internal adapters
     * and tests that already hold an opaque execution ID.
     */
    public BimLwV2ContainerExecutionScope(
        String executionId,
        String sourceBindingDigest
    ) {
        this(
            executionId,
            authorizedLaunchNonce(
                Objects.requireNonNull(executionId, "executionId")
            ),
            sourceBindingDigest
        );
    }

    /** Uses the globally persistent attempt row identity for normal workers. */
    public static BimLwV2ContainerExecutionScope forPersistentAttempt(
        long jobAttemptId,
        long leaseEpoch,
        String fencingToken,
        String leaseOwner,
        BimLwV2IfcWorkerRuntimePort.ModelIdentity source
    ) {
        String safeFencingToken = requireLeaseValue(
            fencingToken,
            "fencingToken"
        );
        String safeLeaseOwner = requireLeaseValue(leaseOwner, "leaseOwner");
        if (jobAttemptId <= 0L || leaseEpoch <= 0L) {
            throw new IllegalArgumentException(
                "persistent launch identity is invalid"
            );
        }
        return new BimLwV2ContainerExecutionScope(
            "job-attempt-" + jobAttemptId,
            persistentLaunchNonce(
                jobAttemptId,
                leaseEpoch,
                safeFencingToken,
                safeLeaseOwner
            ),
            sourceBindingDigest(source)
        );
    }

    /**
     * Uses the exact run ID already authenticated by the E1 native launcher.
     * Signature verification remains outside this storage-neutral value object.
     */
    public static BimLwV2ContainerExecutionScope forAuthorizedRun(
        String authorizedRunId,
        BimLwV2IfcWorkerRuntimePort.ModelIdentity source
    ) {
        String safeAuthorizedRunId = Objects.requireNonNull(
            authorizedRunId,
            "authorizedRunId"
        );
        return new BimLwV2ContainerExecutionScope(
            safeAuthorizedRunId,
            authorizedLaunchNonce(safeAuthorizedRunId),
            sourceBindingDigest(source)
        );
    }

    public static String sourceBindingDigest(
        BimLwV2IfcWorkerRuntimePort.ModelIdentity source
    ) {
        BimLwV2IfcWorkerRuntimePort.ModelIdentity safe = Objects.requireNonNull(
            source,
            "source"
        );
        if (
            safe.projectId() <= 0L
                || safe.modelId() <= 0L
                || safe.fileId() <= 0L
                || safe.revisionId() <= 0L
                || safe.sourceRevisionObjectId() <= 0L
                || safe.sourceObjectVersionId() <= 0L
                || safe.sourceSizeBytes() <= 0L
                || !SOURCE_CHECKSUM.matcher(safe.sourceChecksum()).matches()
        ) {
            throw new IllegalArgumentException(
                "source binding identity is invalid"
            );
        }
        MessageDigest digest = sha256();
        updateBytes(digest, SOURCE_DOMAIN);
        updateLong(digest, safe.projectId());
        updateLong(digest, safe.modelId());
        updateLong(digest, safe.fileId());
        updateString(digest, safe.canonicalAssetUuid());
        updateLong(digest, safe.revisionId());
        updateLong(digest, safe.sourceRevisionObjectId());
        updateLong(digest, safe.sourceObjectVersionId());
        updateString(digest, safe.sourceChecksum());
        updateLong(digest, safe.sourceSizeBytes());
        updateString(digest, safe.sourceMimeType());
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    public String executionHash() {
        MessageDigest digest = sha256();
        updateBytes(digest, EXECUTION_DOMAIN);
        updateString(digest, executionId);
        updateString(digest, launchNonce);
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    @Override
    public String toString() {
        return "BimLwV2ContainerExecutionScope[executionId=<redacted>"
            + ", launchNonce=" + launchNonce
            + ", executionHash=" + executionHash()
            + ", sourceBindingDigest=" + sourceBindingDigest + "]";
    }

    private static String persistentLaunchNonce(
        long jobAttemptId,
        long leaseEpoch,
        String fencingToken,
        String leaseOwner
    ) {
        MessageDigest digest = sha256();
        updateBytes(digest, PERSISTENT_LAUNCH_DOMAIN);
        updateLong(digest, jobAttemptId);
        updateLong(digest, leaseEpoch);
        updateString(digest, fencingToken);
        updateString(digest, leaseOwner);
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private static String authorizedLaunchNonce(String authorizedRunId) {
        MessageDigest digest = sha256();
        updateBytes(digest, AUTHORIZED_LAUNCH_DOMAIN);
        updateString(digest, authorizedRunId);
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private static String requireLeaseValue(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty() || unsafe(safe)) {
            throw new IllegalArgumentException(
                "persistent launch identity is invalid"
            );
        }
        return safe;
    }

    private static void updateLong(MessageDigest digest, long value) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value).array());
    }

    private static void updateString(MessageDigest digest, String value) {
        updateBytes(
            digest,
            Objects.requireNonNull(value, "binding value")
                .getBytes(StandardCharsets.UTF_8)
        );
    }

    private static void updateBytes(MessageDigest digest, byte[] value) {
        digest.update(
            ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array()
        );
        digest.update(value);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static boolean unsafe(String value) {
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0;
    }
}
