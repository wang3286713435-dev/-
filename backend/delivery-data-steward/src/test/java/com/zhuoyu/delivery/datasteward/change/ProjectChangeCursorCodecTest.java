package com.zhuoyu.delivery.datasteward.change;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ProjectChangeCursorCodecTest {

    private static final Instant NOW = Instant.parse("2026-07-23T05:00:00Z");
    private static final String SECRET =
        "a-test-project-change-secret-that-is-long-enough-for-hmac";

    @Test
    void cursorIsOpaqueBoundToOneProjectAndTamperEvident() {
        var codec = new ProjectChangeCursorCodec(
            SECRET,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        String cursor = codec.issue(503L, 91L);

        assertThat(cursor)
            .matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
            .doesNotContain("v1:503:91:");
        assertThat(codec.decode(503L, cursor)).contains(
            new ProjectChangeCursorCodec.DecodedCursor(91L, NOW, false)
        );
        assertThat(codec.decode(504L, cursor)).isEmpty();
        assertThat(codec.decode(503L, cursor + "x")).isEmpty();
    }

    @Test
    void cursorExpiresAfterTwentyFourHoursWithoutBecomingInvalid() {
        var issuer = new ProjectChangeCursorCodec(
            SECRET,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        String cursor = issuer.issue(503L, 91L);
        var reader = new ProjectChangeCursorCodec(
            SECRET,
            Clock.fixed(NOW.plusSeconds(24 * 60 * 60 + 1), ZoneOffset.UTC)
        );

        assertThat(reader.decode(503L, cursor)).contains(
            new ProjectChangeCursorCodec.DecodedCursor(91L, NOW, true)
        );
    }

    @Test
    void refusesInvalidIssueArgumentsAndWeakSecrets() {
        assertThatThrownBy(() -> new ProjectChangeCursorCodec(
            "short",
            Clock.fixed(NOW, ZoneOffset.UTC)
        )).isInstanceOf(IllegalArgumentException.class);

        var codec = new ProjectChangeCursorCodec(
            SECRET,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        assertThatThrownBy(() -> codec.issue(null, 1L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.issue(503L, -1L))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
