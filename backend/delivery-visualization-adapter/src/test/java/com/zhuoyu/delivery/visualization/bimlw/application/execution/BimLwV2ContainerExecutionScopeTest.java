package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2ContainerExecutionScopeTest {

    @Test
    void bindsThePersistentAttemptAndEveryImmutableSourceVersionField() {
        BimLwV2IfcWorkerRuntimePort.ModelIdentity source = source(901L);

        BimLwV2ContainerExecutionScope scope =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                "a".repeat(64),
                "worker-owner",
                source
            );

        assertThat(scope.executionId()).isEqualTo("job-attempt-44");
        assertThat(scope.executionHash()).matches("sha256:[a-f0-9]{64}");
        assertThat(scope.sourceBindingDigest()).matches(
            "sha256:[a-f0-9]{64}"
        );
        assertThat(
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                "a".repeat(64),
                "worker-owner",
                source(902L)
            ).sourceBindingDigest()
        ).isNotEqualTo(scope.sourceBindingDigest());
        assertThat(scope.toString())
            .doesNotContain("job-attempt-44")
            .contains("executionId=<redacted>");
    }

    @Test
    void givesEveryPersistentLeaseIdentityADistinctRedactedLaunchNonce() {
        String fencingToken = "a".repeat(64);
        String leaseOwner = "worker-owner-secret";
        BimLwV2IfcWorkerRuntimePort.ModelIdentity source = source(901L);

        BimLwV2ContainerExecutionScope first =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                fencingToken,
                leaseOwner,
                source
            );
        BimLwV2ContainerExecutionScope nextEpoch =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                8L,
                fencingToken,
                leaseOwner,
                source
            );
        BimLwV2ContainerExecutionScope nextToken =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                "b".repeat(64),
                leaseOwner,
                source
            );
        BimLwV2ContainerExecutionScope nextOwner =
            BimLwV2ContainerExecutionScope.forPersistentAttempt(
                44L,
                7L,
                fencingToken,
                "replacement-owner-secret",
                source
            );

        assertThat(first.launchNonce()).matches("sha256:[a-f0-9]{64}");
        assertThat(nextEpoch.launchNonce()).isNotEqualTo(first.launchNonce());
        assertThat(nextToken.launchNonce()).isNotEqualTo(first.launchNonce());
        assertThat(nextOwner.launchNonce()).isNotEqualTo(first.launchNonce());
        assertThat(nextEpoch.executionHash()).isNotEqualTo(first.executionHash());
        assertThat(nextToken.executionHash()).isNotEqualTo(first.executionHash());
        assertThat(nextOwner.executionHash()).isNotEqualTo(first.executionHash());
        assertThat(first.toString())
            .doesNotContain(fencingToken, leaseOwner)
            .contains("launchNonce=sha256:");
    }

    @Test
    void preservesTheExactAuthorizedRunIdWithoutPuttingItInTheHashReceipt() {
        BimLwV2ContainerExecutionScope scope =
            BimLwV2ContainerExecutionScope.forAuthorizedRun(
                "e1test09",
                source(901L)
            );
        BimLwV2ContainerExecutionScope repeated =
            BimLwV2ContainerExecutionScope.forAuthorizedRun(
                "e1test09",
                source(901L)
            );
        BimLwV2ContainerExecutionScope another =
            BimLwV2ContainerExecutionScope.forAuthorizedRun(
                "e1test10",
                source(901L)
            );

        assertThat(scope.executionId()).isEqualTo("e1test09");
        assertThat(scope.launchNonce())
            .matches("sha256:[a-f0-9]{64}")
            .isEqualTo(repeated.launchNonce())
            .isNotEqualTo(another.launchNonce())
            .doesNotContain("e1test09");
        assertThat(scope.executionHash()).doesNotContain("e1test09");
        assertThat(scope.executionHash())
            .isNotEqualTo(another.executionHash());
    }

    @Test
    void rejectsMissingOrMutableSourceBindings() {
        assertThatThrownBy(() ->
            BimLwV2ContainerExecutionScope.forAuthorizedRun(
                "e1test09",
                new BimLwV2IfcWorkerRuntimePort.ModelIdentity(
                    503L,
                    601L,
                    18_497L,
                    "asset-opaque-001",
                    701L,
                    801L,
                    0L,
                    "e".repeat(64),
                    13L,
                    "model/ifc"
                )
            )
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            new BimLwV2ContainerExecutionScope(
                "../../foreign",
                "sha256:" + "a".repeat(64)
            )
        ).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void portCommandToStringRedactsEverySourceAndExecutionIdentity() {
        BimLwV2IfcWorkerRuntimePort.ModelIdentity identity = source(901L);
        BimLwV2IfcWorkerRuntimePort.Command command =
            new BimLwV2IfcWorkerRuntimePort.Command(
                Path.of("/private/attempt/input/source.ifc"),
                Path.of("/private/attempt/output"),
                identity,
                new BimLwV2DesiredTarget(
                    "secret-worker-build",
                    "secret-converter",
                    "secret-config",
                    "secret-provider"
                ),
                () -> { },
                new BimLwV2SourceMaterializationPort.LocalSourceIdentity(
                    "secret-file-key",
                    identity.sourceSizeBytes(),
                    identity.sourceChecksum()
                ),
                BimLwV2ContainerExecutionScope.forAuthorizedRun(
                    "signed-run-secret",
                    identity
                )
            );

        assertThat(command.toString())
            .contains(
                "sourcePath=<redacted>",
                "modelIdentity=<redacted>",
                "executionScope=<redacted>"
            )
            .doesNotContain(
                "/private/attempt",
                identity.canonicalAssetUuid(),
                identity.sourceChecksum(),
                Long.toString(identity.sourceObjectVersionId()),
                "signed-run-secret",
                "secret-file-key",
                "secret-worker-build"
            );
    }

    private static BimLwV2IfcWorkerRuntimePort.ModelIdentity source(
        long sourceObjectVersionId
    ) {
        return new BimLwV2IfcWorkerRuntimePort.ModelIdentity(
            503L,
            601L,
            18_497L,
            "asset-opaque-001",
            701L,
            801L,
            sourceObjectVersionId,
            "e".repeat(64),
            13L,
            "model/ifc"
        );
    }
}
