package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class BimWorkerRemoteGatewayRoutesTest {

    @Test
    void everyWorkerRouteIsInternalUniqueAndCredentialFree() {
        List<String> routes = Arrays.stream(
                BimWorkerRemoteGatewayRoutes.class.getDeclaredFields())
            .filter(field -> Modifier.isStatic(field.getModifiers()))
            .filter(field -> field.getType() == String.class)
            .map(field -> {
                try {
                    return (String) field.get(null);
                } catch (ReflectiveOperationException impossible) {
                    throw new IllegalStateException(impossible);
                }
            })
            .filter(route -> !route.equals(BimWorkerRemoteGatewayRoutes.BASE))
            .toList();

        assertThat(routes).doesNotHaveDuplicates();
        assertThat(routes).allSatisfy(route -> {
            assertThat(route).startsWith(
                BimWorkerRemoteGatewayRoutes.BASE + "/"
            );
            assertThat(route).doesNotContain("?");
            assertThat(route.toLowerCase()).doesNotContain(
                "credential",
                "token",
                "bucket",
                "object-key",
                "nas"
            );
        });
    }

    @Test
    void transferUploadPublicationAndCleanupRoutesAreFrozen() {
        assertThat(BimWorkerRemoteGatewayRoutes.SOURCE_TICKETS)
            .endsWith("/source/export-tickets");
        assertThat(BimWorkerRemoteGatewayRoutes.SOURCE_SESSIONS)
            .endsWith("/source/transfer-sessions");
        assertThat(BimWorkerRemoteGatewayRoutes.SOURCE_RANGES)
            .endsWith("/source/ranges");
        assertThat(BimWorkerRemoteGatewayRoutes.ARTIFACT_UPLOADS)
            .endsWith("/artifact-uploads");
        assertThat(BimWorkerRemoteGatewayRoutes.ARTIFACT_PARTS)
            .contains("/{sessionHandle}/parts");
        assertThat(BimWorkerRemoteGatewayRoutes.ARTIFACT_FINALIZE)
            .endsWith("/{sessionHandle}:finalize");
        assertThat(BimWorkerRemoteGatewayRoutes.PUBLICATION_STATUS)
            .endsWith("/publications/{commandHandle}");
        assertThat(BimWorkerRemoteGatewayRoutes.CLEANUP_AUTHORIZATION)
            .endsWith("/attempts/{attemptHandle}/cleanup-authorization");
        assertThat(BimWorkerRemoteGatewayRoutes.CLEANUP_ACKNOWLEDGEMENTS)
            .endsWith("/attempts/{attemptHandle}/cleanup-acknowledgements");
    }
}
