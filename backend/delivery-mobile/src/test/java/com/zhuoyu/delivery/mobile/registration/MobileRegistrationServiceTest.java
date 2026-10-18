package com.zhuoyu.delivery.mobile.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.api.MobileDtos.CreateRegistrationRequest;
import com.zhuoyu.delivery.mobile.api.RegistrationState;
import com.zhuoyu.delivery.mobile.auth.MobileTokenCodec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class MobileRegistrationServiceTest {

    @Test
    void consumesVerifiedIntentAndStoresPendingRegistrationWithHashedPassword() {
        MobileRegistrationStore store = mock(MobileRegistrationStore.class);
        UserAccountRepository users = mock(UserAccountRepository.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        MobileTokenCodec tokenCodec = new MobileTokenCodec();
        Instant now = Instant.parse("2026-07-20T04:00:00Z");
        String registrationToken = tokenCodec.issue();
        when(store.findIntentForUpdate(tokenCodec.digest(registrationToken))).thenReturn(Optional.of(
            new MobileRegistrationStore.IntentRecord(
                5L,
                "WECHAT_MINIPROGRAM",
                "wx-app-1",
                "a".repeat(64),
                "13800138000",
                "ISSUED",
                now.plusSeconds(600)
            )
        ));
        when(users.findByPhoneNumber("13800138000")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("Strong-pass-2026")).thenReturn("{bcrypt}encoded-password");
        when(store.insert(argThat(command -> command.state().equals("PENDING")))).thenReturn(88L);
        MobileRegistrationService service = new MobileRegistrationService(
            store,
            users,
            passwordEncoder,
            tokenCodec,
            Clock.fixed(now, ZoneOffset.UTC)
        );

        var response = service.create(new CreateRegistrationRequest(
            registrationToken,
            "张三",
            "小张",
            "申请加入工程管理部",
            "Strong-pass-2026"
        ));

        assertThat(response.registrationId()).isEqualTo(88L);
        assertThat(response.state()).isEqualTo(RegistrationState.PENDING);
        assertThat(response.statusToken()).matches("[A-Za-z0-9_-]{43}");
        verify(store).insert(argThat(command ->
            command.passwordHash().equals("{bcrypt}encoded-password")
                && !command.passwordHash().equals("Strong-pass-2026")
                && command.statusTokenHash().equals(tokenCodec.digest(response.statusToken()))
        ));
        verify(store).markIntentConsumed(5L, now);
    }
}
