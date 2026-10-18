package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimWorkerRemoteGatewayPropertiesTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void rejectsWeakTokenHmacKey() {
        BimWorkerRemoteGatewayProperties properties =
            new BimWorkerRemoteGatewayProperties();
        properties.setTokenHmacKeyBase64("d2Vhaw==");

        assertThatThrownBy(properties::tokenHmacKey)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("token-hmac-key-base64");
    }

    @Test
    void rejectsAThirtyTwoBytePlaceholderKey() {
        BimWorkerRemoteGatewayProperties properties =
            new BimWorkerRemoteGatewayProperties();
        properties.setTokenHmacKeyBase64(
            Base64.getEncoder().encodeToString(new byte[32])
        );

        assertThatThrownBy(properties::tokenHmacKey)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("strong 32-byte secret");
    }

    @Test
    void disabledGatewayDoesNotRequireProductionSecrets() {
        BimWorkerRemoteGatewayProperties properties =
            new BimWorkerRemoteGatewayProperties();

        properties.afterPropertiesSet();
    }

    @Test
    void enabledGatewayAcceptsSeparatePrivateRootsAndBoundedLimits()
        throws Exception {
        BimWorkerRemoteGatewayProperties properties = validProperties();

        properties.afterPropertiesSet();

        assertThat(properties.trustedStagingRoot()).isAbsolute();
        assertThat(properties.trustedPublicationRoot()).isAbsolute();
        assertThat(properties.transferLimits().maxConcurrentRanges())
            .isEqualTo(2);
        assertThat(properties.uploadLimits().maxConcurrentParts())
            .isEqualTo(2);
    }

    @Test
    void rejectsWorldReadableSpoolRoot() throws Exception {
        BimWorkerRemoteGatewayProperties properties = validProperties();
        Files.setPosixFilePermissions(
            properties.getStagingRoot(),
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.OTHERS_READ
            )
        );

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("staging-root")
            .hasMessageContaining("owner-only");
    }

    @Test
    void rejectsUnboundedUploadConcurrency() throws Exception {
        BimWorkerRemoteGatewayProperties properties = validProperties();
        properties.setMaxConcurrentParts(17);

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("max-concurrent-parts");
    }

    @Test
    void rejectsFragmentsProbeImageWithoutImmutableDigest() throws Exception {
        BimWorkerRemoteGatewayProperties properties = validProperties();
        properties.setFragmentsProbeImage("zhuoyu/fragments-probe:latest");

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fragments-probe-image")
            .hasMessageContaining("sha256 digest");
    }

    @Test
    void rejectsFragmentsProbeTimeoutBeyondFifteenMinutes() throws Exception {
        BimWorkerRemoteGatewayProperties properties = validProperties();
        properties.setFragmentsProbeTimeout(Duration.ofMinutes(16));

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("fragments-probe-timeout");
    }

    @Test
    void rejectsMutableArtifactConverterBuildIdentity() throws Exception {
        BimWorkerRemoteGatewayProperties properties = validProperties();
        properties.setWorkerBuildId("windows-bim-node-c8836158");

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("worker-build-id")
            .hasMessageContaining("sha256");
    }

    @Test
    void rejectsMutableProviderVersion() throws Exception {
        BimWorkerRemoteGatewayProperties properties = validProperties();
        properties.setProviderVersion("ifcopenshell-0.8.5");

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("provider-version")
            .hasMessageContaining("sha256");
    }

    private BimWorkerRemoteGatewayProperties validProperties()
        throws Exception {
        Path staging = Files.createDirectory(
            temporaryDirectory.resolve("staging")
        );
        Path publication = Files.createDirectory(
            temporaryDirectory.resolve("publication")
        );
        Path dockerExecutable = Files.writeString(
            temporaryDirectory.resolve("docker"),
            "test executable"
        );
        Set<PosixFilePermission> ownerOnly = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
        );
        Files.setPosixFilePermissions(staging, ownerOnly);
        Files.setPosixFilePermissions(publication, ownerOnly);
        Files.setPosixFilePermissions(dockerExecutable, ownerOnly);
        BimWorkerRemoteGatewayProperties properties =
            new BimWorkerRemoteGatewayProperties();
        properties.setEnabled(true);
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) (index + 1);
        }
        properties.setTokenHmacKeyBase64(
            Base64.getEncoder().encodeToString(key)
        );
        properties.setStagingRoot(staging);
        properties.setPublicationRoot(publication);
        properties.setPublisherInstanceId("gateway-01");
        properties.setExpectedAgentBuildDigest("a".repeat(64));
        properties.setWorkerBuildId("sha256:" + "b".repeat(64));
        properties.setConverterVersion("3.4.7");
        properties.setProviderVersion("sha256:" + "e".repeat(64));
        properties.setConfigDigest("c".repeat(64));
        properties.setFragmentsProbeDockerExecutable(dockerExecutable);
        properties.setFragmentsProbeImage(
            "zhuoyu/fragments-probe@sha256:" + "d".repeat(64)
        );
        return properties;
    }
}
