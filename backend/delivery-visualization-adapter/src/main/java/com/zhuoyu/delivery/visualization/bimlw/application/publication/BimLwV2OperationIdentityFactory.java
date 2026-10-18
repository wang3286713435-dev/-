package com.zhuoyu.delivery.visualization.bimlw.application.publication;

import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * Derives replay-stable opaque operation identities from canonical ledger and
 * verified package evidence. Lease secrets, filesystem paths, and physical
 * object-store coordinates are intentionally excluded.
 */
public final class BimLwV2OperationIdentityFactory {

    private static final String CONTRACT =
        "bim-lw-v2-operation-identity/1";

    public OperationIdentity derive(
        BimLwV2AttemptContext context,
        BimLwV2AttemptTargetMapper.MappedTargets targets,
        VerifiedBimArtifactPackage candidate
    ) {
        BimLwV2AttemptContext safeContext = Objects.requireNonNull(
            context,
            "context"
        );
        BimLwV2AttemptTargetMapper.MappedTargets safeTargets =
            Objects.requireNonNull(targets, "targets");
        VerifiedBimArtifactPackage safeCandidate = Objects.requireNonNull(
            candidate,
            "candidate"
        );

        byte[] targetEvidence = targetEvidence(safeTargets);
        byte[] attemptEvidence = attemptEvidence(safeContext);
        byte[] packageEvidence = packageEvidence(safeCandidate);

        String attemptDigest = digest(
            "ATTEMPT",
            attemptEvidence,
            targetEvidence
        );
        String batchDigest = digest(
            "BATCH",
            utf8(attemptDigest),
            targetEvidence,
            packageEvidence
        );
        String commandDigest = digest(
            "COMMAND",
            utf8(attemptDigest),
            utf8(batchDigest)
        );
        ArtifactStorePort.V2BatchHandle batchHandle =
            new ArtifactStorePort.V2BatchHandle("bimbatch_" + batchDigest);
        ArtifactStorePort.V2AttemptHandle attemptHandle =
            new ArtifactStorePort.V2AttemptHandle(
                "bimattempt_" + attemptDigest
            );
        ArtifactStorePort.V2IdempotencyKey idempotencyKey =
            new ArtifactStorePort.V2IdempotencyKey(
                "bimcmd_" + commandDigest
            );
        return new OperationIdentity(
            batchHandle,
            attemptHandle,
            idempotencyKey,
            deriveReadyEventId(batchHandle, attemptHandle, idempotencyKey)
        );
    }

    /**
     * Reconstructs the exact READY event identity from persisted opaque
     * operation handles. This permits a recovery process to resume after the
     * object batch completed without retaining the local candidate package.
     */
    public UUID deriveReadyEventId(
        ArtifactStorePort.V2BatchHandle batchHandle,
        ArtifactStorePort.V2AttemptHandle attemptHandle,
        ArtifactStorePort.V2IdempotencyKey idempotencyKey
    ) {
        ArtifactStorePort.V2BatchHandle safeBatch = Objects.requireNonNull(
            batchHandle,
            "batchHandle"
        );
        ArtifactStorePort.V2AttemptHandle safeAttempt = Objects.requireNonNull(
            attemptHandle,
            "attemptHandle"
        );
        ArtifactStorePort.V2IdempotencyKey safeCommand = Objects.requireNonNull(
            idempotencyKey,
            "idempotencyKey"
        );
        return uuidV8(digestBytes(
            "READY_EVENT",
            utf8(safeBatch.value()),
            utf8(safeAttempt.value()),
            utf8(safeCommand.value())
        ));
    }

    private static byte[] attemptEvidence(BimLwV2AttemptContext context) {
        return encode(output -> {
            write(output, CONTRACT);
            write(output, context.jobId());
            write(output, context.attemptId());
            write(output, context.attemptNo());
        });
    }

    private static byte[] targetEvidence(
        BimLwV2AttemptTargetMapper.MappedTargets targets
    ) {
        BimLwV2ManifestBinder.CanonicalTarget canonical =
            targets.canonicalTarget();
        BimLwV2ManifestBinder.DesiredTarget desired =
            targets.desiredTarget();
        return encode(output -> {
            write(output, CONTRACT);
            write(output, canonical.projectId());
            write(output, canonical.modelId());
            write(output, canonical.canonicalAssetUuid());
            write(output, canonical.fileId());
            write(output, canonical.revisionId());
            write(output, canonical.sourceObjectVersionId());
            write(output, canonical.storageObjectId());
            write(output, canonical.physicalObjectVersionId());
            write(output, canonical.sourceChecksum());
            write(output, canonical.sourceSizeBytes());
            write(output, desired.profile().name());
            write(output, desired.manifestSchemaVersion());
            write(output, desired.converterName());
            write(output, desired.converterVersion());
            write(output, desired.workerBuildId());
            write(output, desired.configHash());
        });
    }

    private static byte[] packageEvidence(
        VerifiedBimArtifactPackage candidate
    ) {
        return encode(output -> {
            write(output, CONTRACT);
            write(output, candidate.manifestSchemaVersion());
            write(output, candidate.profile().name());
            write(output, candidate.publicationState());
            write(output, candidate.manifest().checksum());
            write(output, candidate.manifest().sizeBytes());
            write(output, candidate.source().format());
            write(output, candidate.source().ifcSchema());
            write(output, candidate.source().checksum());
            write(output, candidate.source().sizeBytes());
            write(output, candidate.converter().name());
            write(output, candidate.converter().version());
            write(output, candidate.converter().webIfcVersion());
            write(output, candidate.converter().workerBuildId());
            write(output, candidate.config().hash());
            write(output, candidate.componentCoverage().complete());
            write(
                output,
                candidate.componentCoverage().sourceGeometryComponents()
            );
            write(
                output,
                candidate.componentCoverage().expectedGeometryComponents()
            );
            write(
                output,
                candidate.componentCoverage().mappedGeometryComponents()
            );
            write(
                output,
                candidate.componentCoverage().excludedNonPickableComponents()
            );
            write(output, candidate.componentCoverage().exclusionPolicy());
            write(output, candidate.componentCoverage().evidenceSource());
            var artifacts = candidate.artifacts().stream()
                .sorted(Comparator.comparing(artifact -> artifact.slot().name()))
                .toList();
            write(output, artifacts.size());
            for (VerifiedBimArtifactPackage.VerifiedArtifact artifact
                : artifacts) {
                write(output, artifact.slot().name());
                write(output, artifact.relativePath());
                write(output, artifact.mimeType());
                write(output, artifact.checksum());
                write(output, artifact.sizeBytes());
            }
        });
    }

    private static String digest(String domain, byte[]... evidence) {
        return HexFormat.of().formatHex(digestBytes(domain, evidence));
    }

    private static byte[] digestBytes(String domain, byte[]... evidence) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
        update(digest, utf8(CONTRACT));
        update(digest, utf8(domain));
        for (byte[] item : evidence) {
            update(digest, Objects.requireNonNull(item, "evidence"));
        }
        return digest.digest();
    }

    private static void update(MessageDigest digest, byte[] value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value.length).array());
        digest.update(value);
    }

    private static UUID uuidV8(byte[] digest) {
        byte[] bytes = digest.clone();
        bytes[6] = (byte) ((bytes[6] & 0x0f) | 0x80);
        bytes[8] = (byte) ((bytes[8] & 0x3f) | 0x80);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] encode(IoWriter writer) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                writer.write(output);
            }
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(
                "in-memory operation identity encoding failed",
                impossible
            );
        }
    }

    private static void write(DataOutputStream output, String value)
        throws IOException {
        byte[] bytes = Objects.requireNonNull(value, "identity value")
            .getBytes(StandardCharsets.UTF_8);
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static void write(DataOutputStream output, long value)
        throws IOException {
        output.writeLong(value);
    }

    private static void write(DataOutputStream output, int value)
        throws IOException {
        output.writeInt(value);
    }

    private static void write(DataOutputStream output, boolean value)
        throws IOException {
        output.writeBoolean(value);
    }

    @FunctionalInterface
    private interface IoWriter {
        void write(DataOutputStream output) throws IOException;
    }

    public record OperationIdentity(
        ArtifactStorePort.V2BatchHandle batchHandle,
        ArtifactStorePort.V2AttemptHandle attemptHandle,
        ArtifactStorePort.V2IdempotencyKey idempotencyKey,
        UUID readyEventId
    ) {

        public OperationIdentity {
            batchHandle = Objects.requireNonNull(batchHandle, "batchHandle");
            attemptHandle = Objects.requireNonNull(
                attemptHandle,
                "attemptHandle"
            );
            idempotencyKey = Objects.requireNonNull(
                idempotencyKey,
                "idempotencyKey"
            );
            readyEventId = Objects.requireNonNull(
                readyEventId,
                "readyEventId"
            );
        }
    }
}
