package com.zhuoyu.delivery.collaboration.messaging.datahub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class DataHubMessagingCursorCodecTest {

    private final DataHubMessagingCursorCodec codec = new DataHubMessagingCursorCodec(
        "0123456789abcdef0123456789abcdef",
        "datahub-messaging-v1"
    );

    @Test
    void signs_the_cursor_and_binds_it_to_user_auth_version_and_membership() {
        var marker = new DataHubMessagingCursorCodec.Marker(
            42L,
            3L,
            "membership-fingerprint",
            1_754_179_200_000L,
            503L,
            "cnv_0123456789abcdef0123456789abcdef"
        );

        String token = codec.encode(marker);

        assertThat(codec.decode(token, 42L, 3L, "membership-fingerprint"))
            .isEqualTo(marker);
        assertThatThrownBy(() -> codec.decode(token, 43L, 3L, "membership-fingerprint"))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("CORE_COLLABORATION_MESSAGE_CURSOR_INVALID");
        assertThatThrownBy(() -> codec.decode(token + "x", 42L, 3L, "membership-fingerprint"))
            .isInstanceOf(BusinessException.class);
    }
}
