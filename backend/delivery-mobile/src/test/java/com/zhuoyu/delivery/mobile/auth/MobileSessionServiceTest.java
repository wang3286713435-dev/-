package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileDeviceDto;
import com.zhuoyu.delivery.mobile.api.DevicePlatform;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.List;
import org.junit.jupiter.api.Test;

class MobileSessionServiceTest {

    @Test
    void issuesShortOpaqueAccessAndLongRefreshWhilePersistingOnlyDigests() {
        MobileSessionStore store = mock(MobileSessionStore.class);
        MobileTokenCodec codec = new MobileTokenCodec();
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        MobileSessionProperties properties = new MobileSessionProperties();
        properties.setAccessTokenTtl(Duration.ofMinutes(15));
        properties.setRefreshTokenTtl(Duration.ofDays(30));
        when(store.lockUserForSession(42L)).thenReturn(Optional.of(
            new MobileSessionStore.UserSessionAccount("ACTIVE", "COMPANY", 3L)
        ));
        MobileSessionService service = new MobileSessionService(
            store,
            codec,
            properties,
            Clock.fixed(now, ZoneOffset.UTC)
        );

        var session = service.issue(
            42L,
            new MobileDeviceDto("wx-device-1", "iPhone", DevicePlatform.WECHAT_MINIPROGRAM, "iOS 18"),
            7L
        );

        assertThat(session.tokenType()).isEqualTo("Bearer");
        assertThat(session.employeeId()).isEqualTo(42L);
        assertThat(session.currentProjectId()).isEqualTo(7L);
        assertThat(session.accessTokenExpiresAt()).isEqualTo(now.plus(Duration.ofMinutes(15)));
        assertThat(session.refreshTokenExpiresAt()).isEqualTo(now.plus(Duration.ofDays(30)));
        assertThat(session.accessToken()).isNotEqualTo(session.refreshToken());
        verify(store).upsert(argThat(command ->
            command.userId().equals(42L)
                && command.deviceId().equals("wx-device-1")
                && command.accessTokenHash().equals(codec.digest(session.accessToken()))
                && command.refreshTokenHash().equals(codec.digest(session.refreshToken()))
                && !command.accessTokenHash().equals(session.accessToken())
                && !command.refreshTokenHash().equals(session.refreshToken())
        ));
        var lockOrder = inOrder(store);
        lockOrder.verify(store).lockUserForSession(42L);
        lockOrder.verify(store).upsert(any());
    }

    @Test
    void rotatesRefreshTokenAndRejectsReuseByReplacingItsDigestAtomically() {
        MobileSessionStore store = mock(MobileSessionStore.class);
        MobileTokenCodec codec = new MobileTokenCodec();
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        MobileSessionProperties properties = new MobileSessionProperties();
        properties.setAccessTokenTtl(Duration.ofMinutes(15));
        properties.setRefreshTokenTtl(Duration.ofDays(30));
        MobileSessionService service = new MobileSessionService(
            store,
            codec,
            properties,
            Clock.fixed(now, ZoneOffset.UTC)
        );
        String oldRefresh = codec.issue();
        String oldRefreshHash = codec.digest(oldRefresh);
        when(store.findRefreshBinding(oldRefreshHash)).thenReturn(Optional.of(
            new MobileSessionStore.RefreshBinding(42L)
        ));
        when(store.lockUserForSession(42L)).thenReturn(Optional.of(
            new MobileSessionStore.UserSessionAccount("ACTIVE", "COMPANY", 1L)
        ));
        when(store.findByRefreshHashForUpdate(oldRefreshHash)).thenReturn(Optional.of(
            new MobileSessionStore.SessionRecord(
                9L,
                42L,
                "wx-device-1",
                "iPhone",
                "WECHAT_MINIPROGRAM",
                "iOS 18",
                7L,
                "ACTIVE",
                "ACTIVE",
                now.plus(Duration.ofDays(2)),
                now.minusSeconds(60)
            )
        ));

        var refreshed = service.refresh(oldRefresh, "wx-device-1");

        assertThat(refreshed.refreshToken()).isNotEqualTo(oldRefresh);
        assertThat(refreshed.employeeId()).isEqualTo(42L);
        assertThat(refreshed.currentProjectId()).isEqualTo(7L);
        verify(store).rotate(argThat(command ->
            command.sessionId().equals(9L)
                && command.expectedRefreshTokenHash().equals(oldRefreshHash)
                && command.refreshTokenHash().equals(codec.digest(refreshed.refreshToken()))
                && command.accessTokenHash().equals(codec.digest(refreshed.accessToken()))
        ));
        var lockOrder = inOrder(store);
        lockOrder.verify(store).findRefreshBinding(oldRefreshHash);
        lockOrder.verify(store).lockUserForSession(42L);
        lockOrder.verify(store).findByRefreshHashForUpdate(oldRefreshHash);
        lockOrder.verify(store).rotate(any());
    }

    @Test
    void listsOwnedDevicesAndMarksOnlyTheCallingSessionAsCurrent() {
        MobileSessionStore store = mock(MobileSessionStore.class);
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        when(store.listActiveByUser(42L)).thenReturn(List.of(
            new MobileSessionStore.DeviceSessionRecord(
                9L, "wx-device-1", "iPhone", "WECHAT_MINIPROGRAM", "iOS 18",
                now.minusSeconds(300), now.minusSeconds(60)
            )
        ));
        MobileSessionService service = new MobileSessionService(
            store,
            new MobileTokenCodec(),
            new MobileSessionProperties(),
            Clock.fixed(now, ZoneOffset.UTC)
        );

        var devices = service.listDevices(42L, 9L);

        assertThat(devices).singleElement().satisfies(device -> {
            assertThat(device.deviceId()).isEqualTo("wx-device-1");
            assertThat(device.current()).isTrue();
        });
    }

    @Test
    void rejectsRefreshWhenTheAuthorizationVersionChanged() {
        MobileSessionStore store = mock(MobileSessionStore.class);
        MobileTokenCodec codec = new MobileTokenCodec();
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        String refresh = codec.issue();
        when(store.findRefreshBinding(codec.digest(refresh))).thenReturn(Optional.of(
            new MobileSessionStore.RefreshBinding(42L)
        ));
        when(store.lockUserForSession(42L)).thenReturn(Optional.of(
            new MobileSessionStore.UserSessionAccount("ACTIVE", "COMPANY", 2L)
        ));
        when(store.findByRefreshHashForUpdate(codec.digest(refresh))).thenReturn(Optional.of(
            new MobileSessionStore.SessionRecord(
                9L,
                42L,
                "wx-device-1",
                "iPhone",
                "WECHAT_MINIPROGRAM",
                "iOS 18",
                7L,
                "ACTIVE",
                "ACTIVE",
                now.plus(Duration.ofDays(2)),
                now.minusSeconds(60),
                1L,
                2L
            )
        ));
        MobileSessionService service = new MobileSessionService(
            store,
            codec,
            new MobileSessionProperties(),
            Clock.fixed(now, ZoneOffset.UTC)
        );

        assertThatThrownBy(() -> service.refresh(refresh, "wx-device-1"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_AUTH_SESSION_EXPIRED");
    }
}
