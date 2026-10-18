package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializationException;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer;
import java.nio.file.Path;
import java.util.Objects;

/** Bridges the exact objectified source reader into attempt execution. */
public final class BimSourceMaterializerExecutionAdapter
    implements BimLwV2SourceMaterializationPort {

    private final BimSourceMaterializer materializer;
    private final GrantProvider issuer;

    public BimSourceMaterializerExecutionAdapter(
        BimSourceMaterializer materializer,
        GrantProvider issuer
    ) {
        this.materializer = Objects.requireNonNull(
            materializer,
            "materializer"
        );
        this.issuer = Objects.requireNonNull(issuer, "issuer");
    }

    @FunctionalInterface
    public interface GrantProvider {
        ExactSourceGrant issue(ExactSourceGrantClaim claim);
    }

    @Override
    public MaterializedSource materializeOwned(
        SourceRequest request,
        Path newAttemptRoot,
        BimLwV2AttemptOwnershipProbe ownershipProbe,
        BimLwV2LocalAttemptCleanupPort.Registration cleanupRegistration
    ) {
        SourceRequest safe = Objects.requireNonNull(request, "request");
        BimLwV2AttemptOwnershipProbe probe = Objects.requireNonNull(
            ownershipProbe,
            "ownershipProbe"
        );
        checkpoint(probe);
        ExactSourceGrant grant;
        try {
            grant = Objects.requireNonNull(
                issuer.issue(new ExactSourceGrantClaim(
                    safe.attemptId(),
                    safe.jobId(),
                    safe.leaseEpoch(),
                    safe.fencingToken()
                )),
                "exact source grant"
            );
            requireCanonicalGrant(safe, grant);
        } catch (RuntimeException unavailable) {
            throw new BimSourceMaterializationException(
                "BIM_SOURCE_GRANT_UNAVAILABLE",
                "模型源文件读取授权不可用",
                unavailable
            );
        }
        checkpoint(probe);
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(
                grant,
                newAttemptRoot,
                () -> checkpoint(probe),
                Objects.requireNonNull(
                    cleanupRegistration,
                    "cleanupRegistration"
                ).markerNonce()
            );
        return new MaterializedSource() {
            @Override
            public Path attemptRoot() {
                return materialized.attemptRoot();
            }

            @Override
            public Path sourcePath() {
                return materialized.path();
            }

            @Override
            public LocalSourceIdentity localSourceIdentity() {
                BimSourceMaterializer.LocalSourceIdentity identity =
                    materialized.localSourceIdentity();
                return new LocalSourceIdentity(
                    identity.fileKey(),
                    identity.sizeBytes(),
                    identity.checksum()
                );
            }

            @Override
            public void close() {
                materialized.close();
            }

            @Override
            public String toString() {
                return "MaterializedSource[attemptRoot=<redacted>, sourcePath=<redacted>]";
            }
        };
    }

    private static void checkpoint(BimLwV2AttemptOwnershipProbe probe) {
        try {
            probe.assertOwned();
        } catch (BimLwV2AttemptOwnershipLostException ownershipLost) {
            throw new BimSourceMaterializationException(
                "BIM_SOURCE_OWNERSHIP_LOST",
                "模型源文件读取所有权已失效",
                ownershipLost
            );
        }
    }

    private static void requireCanonicalGrant(
        SourceRequest expected,
        ExactSourceGrant actual
    ) {
        boolean exact = actual.attemptId() == expected.attemptId()
            && actual.jobId() == expected.jobId()
            && actual.leaseEpoch() == expected.leaseEpoch()
            && actual.projectId() == expected.projectId()
            && actual.fileId() == expected.fileId()
            && actual.revisionId() == expected.revisionId()
            && actual.sourceRevisionObjectId()
                == expected.sourceRevisionObjectId()
            && actual.sourceObjectVersionId()
                == expected.sourceObjectVersionId()
            && actual.storageObjectId() == expected.sourceStorageObjectId()
            && constantTimeEquals(
                actual.physicalObjectVersionId(),
                expected.sourcePhysicalObjectVersionId()
            )
            && constantTimeEquals(actual.checksum(), expected.checksum())
            && actual.sizeBytes() == expected.sizeBytes()
            && actual.mimeType().equals(expected.mimeType())
            && actual.sourceFormat().equals(expected.sourceFormat())
            && actual.audience().equals(expected.audience());
        if (!exact) {
            throw new BimSourceMaterializationException(
                "BIM_SOURCE_GRANT_BINDING_MISMATCH",
                "模型源文件读取授权与任务台账不一致"
            );
        }
    }

    private static boolean constantTimeEquals(String left, String right) {
        return java.security.MessageDigest.isEqual(
            Objects.requireNonNull(left, "left")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8),
            Objects.requireNonNull(right, "right")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
    }
}
