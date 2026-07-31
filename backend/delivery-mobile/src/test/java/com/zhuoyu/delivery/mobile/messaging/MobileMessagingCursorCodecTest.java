package com.zhuoyu.delivery.mobile.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MobileMessagingCursorCodecTest {

    private final MobileMessagingCursorCodec codec = new MobileMessagingCursorCodec(
        "0123456789abcdef0123456789abcdef",
        "mobile-messaging-v1"
    );

    @Test
    void round_trips_a_composite_incremental_cursor_without_exposing_project_cursors() {
        var cursor = new MobileMessagingCursorCodec.Cursor(
            MobileMessagingCursorCodec.Kind.INBOX_UPDATES,
            42L,
            7L,
            "membership-digest",
            0L,
            "",
            "",
            Map.of("503", "opaque-503", "504", "opaque-504")
        );

        String token = codec.encode(cursor);
        var decoded = codec.decode(
            token,
            MobileMessagingCursorCodec.Kind.INBOX_UPDATES,
            42L,
            7L,
            "membership-digest"
        );

        assertThat(decoded.projectCursors()).containsEntry("503", "opaque-503");
        assertThat(token).doesNotContain("opaque-503", "membership-digest");
    }

    @Test
    void closes_an_old_cursor_after_project_membership_or_account_version_changes() {
        String token = codec.encode(new MobileMessagingCursorCodec.Cursor(
            MobileMessagingCursorCodec.Kind.MENTION_HISTORY,
            42L,
            7L,
            "old-membership",
            123L,
            "503",
            "msg_1",
            Map.of()
        ));

        assertThatThrownBy(() -> codec.decode(
            token,
            MobileMessagingCursorCodec.Kind.MENTION_HISTORY,
            42L,
            8L,
            "new-membership"
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MOBILE_MESSAGING_CURSOR_INVALID");
    }
}
