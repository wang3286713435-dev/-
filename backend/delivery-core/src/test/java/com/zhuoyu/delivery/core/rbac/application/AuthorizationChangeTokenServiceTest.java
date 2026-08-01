package com.zhuoyu.delivery.core.rbac.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.core.config.JwtProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class AuthorizationChangeTokenServiceTest {

    @Test
    void tokenRoundTripBindsOperatorTargetDigestAndAuthorizationVersion() {
        JwtProperties properties = new JwtProperties();
        properties.setIssuer("zhuoyu-test");
        properties.setSecret("test-secret-test-secret-test-secret-test-secret-test-secret-1234");
        properties.setAccessTokenTtl(Duration.ofMinutes(15));
        properties.setRefreshTokenTtl(Duration.ofDays(1));
        AuthorizationChangeTokenService service = new AuthorizationChangeTokenService(properties);

        AuthorizationChangeToken issued = service.issue(
            1L,
            8L,
            "EMPLOYEE_PROJECT_ROLES",
            "request-digest",
            7L
        );

        AuthorizationChangeTokenClaims claims = service.parse(issued.value());
        assertThat(claims.operatorId()).isEqualTo(1L);
        assertThat(claims.targetUserId()).isEqualTo(8L);
        assertThat(claims.changeType()).isEqualTo("EMPLOYEE_PROJECT_ROLES");
        assertThat(claims.requestDigest()).isEqualTo("request-digest");
        assertThat(claims.targetAuthVersion()).isEqualTo(7L);
        assertThat(claims.expiresAt()).isEqualTo(issued.expiresAt());
    }
}
