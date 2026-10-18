package com.zhuoyu.delivery.collaboration.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class ProjectAuditCursorCodecTest {

    @Test
    void encryptsAndRestoresOneProjectMemberCursorWithoutExposingDatabaseIds() {
        var codec = new ProjectAuditCursorCodec(
            "candidate-audit-cursor-secret-at-least-32-bytes",
            "v1"
        );

        var input = new ProjectAuditCursorCodec.Cursor(
            503L,
            81L,
            917L
        );
        String cursor = codec.encode(input);
        String secondCursor = codec.encode(input);

        assertThat(cursor).matches("aud_[A-Za-z0-9_-]+");
        assertThat(secondCursor).matches("aud_[A-Za-z0-9_-]+");
        assertThat(cursor).isNotEqualTo(secondCursor);
        assertThat(codec.decode(cursor, 503L, 81L).beforeId()).isEqualTo(917L);
        assertThat(codec.decode(secondCursor, 503L, 81L).beforeId()).isEqualTo(917L);
    }

    @Test
    void rejectsTamperingCrossProjectAndAnotherMember() {
        var codec = new ProjectAuditCursorCodec(
            "candidate-audit-cursor-secret-at-least-32-bytes",
            "v1"
        );
        String cursor = codec.encode(new ProjectAuditCursorCodec.Cursor(
            503L,
            81L,
            917L
        ));
        int tamperIndex = 8;
        char replacement = cursor.charAt(tamperIndex) == 'A' ? 'B' : 'A';
        String tampered = cursor.substring(0, tamperIndex)
            + replacement
            + cursor.substring(tamperIndex + 1);

        assertInvalid(() -> codec.decode(tampered, 503L, 81L));
        assertInvalid(() -> codec.decode(cursor, 504L, 81L));
        assertInvalid(() -> codec.decode(cursor, 503L, 82L));
    }

    private static void assertInvalid(Runnable operation) {
        assertThatThrownBy(operation::run)
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_AUDIT_CURSOR_INVALID")
            );
    }
}
