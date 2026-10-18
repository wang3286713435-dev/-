package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.context.annotation.Profile;

class BimWorkerRemoteGatewaySecurityConfigurationTest {

    @Test
    void isFailClosedAndHigherPriorityThanEmployeeSecurity() throws Exception {
        ConditionalOnProperty gate =
            BimWorkerRemoteGatewaySecurityConfiguration.class
                .getAnnotation(ConditionalOnProperty.class);
        Order order = BimWorkerRemoteGatewaySecurityConfiguration.class
            .getDeclaredMethod(
                "remoteBimWorkerSecurityFilterChain",
                org.springframework.security.config.annotation.web.builders
                    .HttpSecurity.class,
                BimWorkerRemoteGatewayCertificateFilter.class
            )
            .getAnnotation(Order.class);

        assertThat(gate.name()).containsExactly(
            "delivery.bim-lw.remote-gateway.enabled"
        );
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();
        assertThat(order.value()).isLessThan(0);
    }

    @Test
    void dedicatedGatewayDeniesEveryNonWorkerRoute() throws Exception {
        var method = BimWorkerRemoteGatewaySecurityConfiguration.class
            .getDeclaredMethod(
                "remoteBimWorkerDenyAllOtherRequests",
                org.springframework.security.config.annotation.web.builders
                    .HttpSecurity.class
            );
        Order order = method.getAnnotation(Order.class);
        Profile profile = method.getAnnotation(Profile.class);
        String source = java.nio.file.Files.readString(
            java.nio.file.Path.of(
                "src/main/java/com/zhuoyu/delivery/app/bimlw/"
                    + "BimWorkerRemoteGatewaySecurityConfiguration.java"
            )
        );

        assertThat(profile.value()).containsExactly("bim-worker-gateway");
        assertThat(order.value()).isEqualTo(-19);
        assertThat(source)
            .contains("remoteBimWorkerDenyAllOtherRequests")
            .contains(".securityMatcher(\"/**\")")
            .contains(".anyRequest().denyAll()");
    }
}
