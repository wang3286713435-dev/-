package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/** Frozen server-side policy for one remote worker rollout. */
public record BimWorkerRemoteControlPolicy(
    String expectedAgentBuildDigest,
    String workerBuildId,
    String converterVersion,
    String providerVersion,
    String configDigest,
    int leaseSeconds,
    Duration maxClockSkew,
    Duration replayRetention
) {

    public static final String PROVIDER_ID = "IFC_OPEN_SOURCE";
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern OCI_SHA_256 = Pattern.compile(
        "sha256:[0-9a-f]{64}"
    );

    public BimWorkerRemoteControlPolicy(
        String expectedAgentBuildDigest,
        String workerBuildId,
        String converterVersion,
        String providerVersion,
        String configDigest,
        int leaseSeconds
    ) {
        this(
            expectedAgentBuildDigest,
            workerBuildId,
            converterVersion,
            providerVersion,
            configDigest,
            leaseSeconds,
            Duration.ofMinutes(2),
            Duration.ofHours(1)
        );
    }

    public BimWorkerRemoteControlPolicy {
        expectedAgentBuildDigest = digest(
            expectedAgentBuildDigest,
            "expectedAgentBuildDigest"
        );
        workerBuildId = immutableDigest(workerBuildId, "workerBuildId");
        converterVersion = text(converterVersion, "converterVersion");
        providerVersion = immutableDigest(providerVersion, "providerVersion");
        configDigest = digest(configDigest, "configDigest");
        if (leaseSeconds < 1 || leaseSeconds > 3_600) {
            throw new IllegalArgumentException(
                "leaseSeconds must be between one and 3600"
            );
        }
        maxClockSkew = boundedDuration(
            maxClockSkew,
            Duration.ofMinutes(5),
            "maxClockSkew"
        );
        replayRetention = boundedDuration(
            replayRetention,
            Duration.ofDays(30),
            "replayRetention"
        );
        if (replayRetention.compareTo(maxClockSkew) <= 0) {
            throw new IllegalArgumentException(
                "replayRetention must be longer than maxClockSkew"
            );
        }
    }

    public BimWorkerControlContracts.ArtifactPackagePlan packagePlan() {
        String canonical = BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION
            + "\n"
            + BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> slot.name()
                    + ":"
                    + slot.defaultFileName()
                    + ":"
                    + slot.defaultMimeType())
                .reduce((left, right) -> left + "\n" + right)
                .orElseThrow();
        return new BimWorkerControlContracts.ArtifactPackagePlan(
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            BimArtifactPayloadSlot.requiredSlots(),
            sha256(canonical)
        );
    }

    private static String digest(String value, String field) {
        if (value == null || !SHA_256.matcher(value).matches()) {
            throw new IllegalArgumentException(
                field + " must be a lowercase SHA-256 digest"
            );
        }
        return value;
    }

    private static String text(String value, String field) {
        String safe = Objects.requireNonNull(value, field).trim();
        if (safe.isEmpty() || safe.length() > 128) {
            throw new IllegalArgumentException(
                field + " must contain between one and 128 characters"
            );
        }
        return safe;
    }

    private static String immutableDigest(String value, String field) {
        String safe = text(value, field);
        if (!OCI_SHA_256.matcher(safe).matches()) {
            throw new IllegalArgumentException(
                field + " must be an immutable sha256 digest"
            );
        }
        return safe;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static Duration boundedDuration(
        Duration value,
        Duration maximum,
        String field
    ) {
        Duration safe = Objects.requireNonNull(value, field);
        if (safe.isZero() || safe.isNegative() || safe.compareTo(maximum) > 0) {
            throw new IllegalArgumentException(
                field + " must be positive and at most " + maximum
            );
        }
        return safe;
    }
}
