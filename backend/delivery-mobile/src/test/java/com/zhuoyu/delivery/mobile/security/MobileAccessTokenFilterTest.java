package com.zhuoyu.delivery.mobile.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.mobile.auth.MobileSessionStore;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class MobileAccessTokenFilterTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesOpaqueBearerAgainstActiveServerSideDeviceSession() throws Exception {
        MobileSessionStore sessions = mock(MobileSessionStore.class);
        MobileTokenCodec codec = new MobileTokenCodec();
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        String accessToken = codec.issue();
        when(sessions.findByAccessHash(codec.digest(accessToken), now)).thenReturn(Optional.of(
            new MobileSessionStore.AccessSessionRecord(
                9L,
                42L,
                "zhangsan",
                "wx-device-1",
                7L,
                now.plusSeconds(900),
                "ACTIVE",
                "COMPANY"
            )
        ));
        MobileAccessTokenFilter filter = new MobileAccessTokenFilter(
            sessions,
            codec,
            Clock.fixed(now, ZoneOffset.UTC)
        );
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/mobile/v1/me");
        request.addHeader("Authorization", "Bearer " + accessToken);

        filter.doFilter(request, new MockHttpServletResponse(), (ignoredRequest, ignoredResponse) -> {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            assertThat(authentication.getPrincipal()).isEqualTo(
                new AuthenticatedPrincipal(42L, "zhangsan", 7L)
            );
            assertThat(authentication.getDetails()).isEqualTo(
                new MobileSessionIdentity(9L, "wx-device-1")
            );
            assertThat(authentication.getCredentials()).isNull();
        });
    }
}
