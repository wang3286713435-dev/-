package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/** Remote claim and exact logical-source contracts for one BIM attempt. */
public final class BimWorkerAttemptContracts {

    private static final Pattern OPAQUE_ATTEMPT_CREDENTIAL = Pattern.compile(
        "bimcred_[0-9a-f]{64}"
    );
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    private BimWorkerAttemptContracts() {
    }

    public enum SourceFormat {
        IFC,
        RVT
    }

    public record SourceDescriptor(
        String sourceHandle,
        String projectHandle,
        String modelHandle,
        String fileHandle,
        String revisionHandle,
        String sourceBindingDigest,
        SourceFormat format,
        long sizeBytes,
        String contentSha256,
        String contentType
    ) {
        public SourceDescriptor {
            sourceHandle = requireOpaqueHandle(
                sourceHandle,
                "bimsource_",
                "sourceHandle"
            );
            projectHandle = requireOpaqueHandle(
                projectHandle,
                "bimproject_",
                "projectHandle"
            );
            modelHandle = requireOpaqueHandle(
                modelHandle,
                "bimmodel_",
                "modelHandle"
            );
            fileHandle = requireOpaqueHandle(
                fileHandle,
                "bimfile_",
                "fileHandle"
            );
            revisionHandle = requireOpaqueHandle(
                revisionHandle,
                "bimrevision_",
                "revisionHandle"
            );
            if (sourceBindingDigest == null
                || !SHA_256.matcher(sourceBindingDigest).matches()) {
                throw new IllegalArgumentException(
                    "sourceBindingDigest must be a lowercase SHA-256 digest"
                );
            }
            format = Objects.requireNonNull(format, "format");
            if (sizeBytes <= 0L) {
                throw new IllegalArgumentException(
                    "sizeBytes must be positive"
                );
            }
            if (contentSha256 == null
                || !SHA_256.matcher(contentSha256).matches()) {
                throw new IllegalArgumentException(
                    "contentSha256 must be a lowercase SHA-256 digest"
                );
            }
            boolean supportedContentType = switch (format) {
                case IFC -> "application/ifc".equals(contentType)
                    || "application/x-step".equals(contentType)
                    || "model/ifc".equals(contentType);
                case RVT -> "application/vnd.autodesk.revit".equals(
                    contentType
                );
            };
            if (!supportedContentType) {
                throw new IllegalArgumentException(
                    "contentType does not match " + format + " source format"
                );
            }
        }
    }

    public record ClaimedAttempt(
        String attemptCredential,
        String nodeId,
        String jobHandle,
        String attemptHandle,
        BimWorkerNodeContracts.NodeCapability capability,
        long leaseEpoch,
        String fencingTokenDigest,
        Instant leaseIssuedAt,
        Instant leaseExpiresAt,
        SourceDescriptor source
    ) {
        public ClaimedAttempt {
            if (attemptCredential == null
                || !OPAQUE_ATTEMPT_CREDENTIAL.matcher(
                    attemptCredential
                ).matches()) {
                throw new IllegalArgumentException(
                    "attemptCredential must be an opaque 256-bit credential"
                );
            }
            nodeId = requireOpaqueHandle(
                nodeId,
                "bimnode_",
                "nodeId"
            );
            jobHandle = requireOpaqueHandle(
                jobHandle,
                "bimjob_",
                "jobHandle"
            );
            attemptHandle = requireOpaqueHandle(
                attemptHandle,
                "bimattempt_",
                "attemptHandle"
            );
            capability = Objects.requireNonNull(capability, "capability");
            if (leaseEpoch <= 0L) {
                throw new IllegalArgumentException(
                    "leaseEpoch must be positive"
                );
            }
            if (fencingTokenDigest == null
                || !SHA_256.matcher(fencingTokenDigest).matches()) {
                throw new IllegalArgumentException(
                    "fencingTokenDigest must be a lowercase SHA-256 digest"
                );
            }
            leaseIssuedAt = Objects.requireNonNull(
                leaseIssuedAt,
                "leaseIssuedAt"
            );
            leaseExpiresAt = Objects.requireNonNull(
                leaseExpiresAt,
                "leaseExpiresAt"
            );
            if (!leaseExpiresAt.isAfter(leaseIssuedAt)) {
                throw new IllegalArgumentException(
                    "lease must expire after issue"
                );
            }
            source = Objects.requireNonNull(source, "source");
            if (!supports(capability, source.format())) {
                throw new IllegalArgumentException(
                    "capability does not support the claimed source format"
                );
            }
        }

        @Override
        public String toString() {
            return "ClaimedAttempt[attemptCredential=<redacted>, nodeId="
                + nodeId
                + ", jobHandle="
                + jobHandle
                + ", attemptHandle="
                + attemptHandle
                + ", capability="
                + capability
                + ", leaseEpoch="
                + leaseEpoch
                + ", fencingTokenDigest="
                + fencingTokenDigest
                + ", leaseIssuedAt="
                + leaseIssuedAt
                + ", leaseExpiresAt="
                + leaseExpiresAt
                + ", source="
                + source
                + "]";
        }
    }

    private static String requireOpaqueHandle(
        String value,
        String prefix,
        String field
    ) {
        if (value == null
            || !value.startsWith(prefix)
            || !SHA_256.matcher(value.substring(prefix.length())).matches()) {
            throw new IllegalArgumentException(
                field + " must be an opaque " + prefix + " handle"
            );
        }
        return value;
    }

    private static boolean supports(
        BimWorkerNodeContracts.NodeCapability capability,
        SourceFormat format
    ) {
        return switch (format) {
            case IFC -> capability
                == BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE;
            case RVT -> capability
                == BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE;
        };
    }
}
