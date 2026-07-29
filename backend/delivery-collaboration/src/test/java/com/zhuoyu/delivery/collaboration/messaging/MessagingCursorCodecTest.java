package com.zhuoyu.delivery.collaboration.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class MessagingCursorCodecTest {

    private final MessagingCursorCodec codec = new MessagingCursorCodec(
        "candidate-only-messaging-cursor-secret-32",
        "v1"
    );

    @Test
    void signsCursorForOneProjectConversationAndDirection() {
        String token = codec.encode(new MessagingCursorCodec.Cursor(
            503L,
            "cnv_0123456789abcdef0123456789abcdef",
            "mbr_0123456789abcdef0123456789abcdef",
            2L,
            MessagingCursorCodec.Direction.AFTER,
            42L
        ));

        assertThat(codec.decode(
            token,
            503L,
            "cnv_0123456789abcdef0123456789abcdef",
            "mbr_0123456789abcdef0123456789abcdef",
            2L,
            MessagingCursorCodec.Direction.AFTER
        ).sequence()).isEqualTo(42L);
        assertThatThrownBy(() -> codec.decode(
            token,
            504L,
            "cnv_0123456789abcdef0123456789abcdef",
            "mbr_0123456789abcdef0123456789abcdef",
            2L,
            MessagingCursorCodec.Direction.AFTER
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("COLLAB_MESSAGE_CURSOR_INVALID")
        );
        assertThatThrownBy(() -> codec.decode(
            token,
            503L,
            "cnv_0123456789abcdef0123456789abcdef",
            "mbr_0123456789abcdef0123456789abcdef",
            2L,
            MessagingCursorCodec.Direction.BEFORE
        )).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> codec.decode(
            token,
            503L,
            "cnv_0123456789abcdef0123456789abcdef",
            "mbr_ffffffffffffffffffffffffffffffff",
            2L,
            MessagingCursorCodec.Direction.AFTER
        )).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> codec.decode(
            token,
            503L,
            "cnv_0123456789abcdef0123456789abcdef",
            "mbr_0123456789abcdef0123456789abcdef",
            3L,
            MessagingCursorCodec.Direction.AFTER
        )).isInstanceOf(BusinessException.class);
    }
}
