package com.zhuoyu.delivery.datasteward.change;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ProjectChangeCursorCodec {

    static final Duration CURSOR_TTL = Duration.ofHours(24);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String VERSION = "v1";
    private static final int MINIMUM_SECRET_LENGTH = 32;

    private final byte[] secret;
    private final Clock clock;

    public ProjectChangeCursorCodec(
        @Value(
            "${delivery.project-changes.cursor-secret:"
                + "${delivery.security.jwt.secret:change-cursor-development-only-secret}}"
        )
        String secret,
        Clock clock
    ) {
        String normalizedSecret = secret == null ? "" : secret.trim();
        if (normalizedSecret.length() < MINIMUM_SECRET_LENGTH) {
            throw new IllegalArgumentException(
                "Project change cursor secret must contain at least 32 characters"
            );
        }
        this.secret = normalizedSecret.getBytes(StandardCharsets.UTF_8);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public String issue(Long projectId, long eventId) {
        if (projectId == null || projectId <= 0 || eventId < 0) {
            throw new IllegalArgumentException("Project change cursor scope is invalid");
        }
        Instant issuedAt = clock.instant();
        String payload =
            VERSION + ":" + projectId + ":" + eventId + ":" + issuedAt.getEpochSecond();
        String encodedPayload = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return encodedPayload + "." + signature(encodedPayload);
    }

    public Optional<DecodedCursor> decode(Long expectedProjectId, String cursor) {
        if (expectedProjectId == null
            || expectedProjectId <= 0
            || cursor == null
            || cursor.isBlank()) {
            return Optional.empty();
        }
        try {
            String[] parts = cursor.trim().split("\\.", -1);
            if (parts.length != 2
                || !constantTimeEquals(signature(parts[0]), parts[1])) {
                return Optional.empty();
            }
            String payload = new String(
                Base64.getUrlDecoder().decode(parts[0]),
                StandardCharsets.UTF_8
            );
            String[] values = payload.split(":", -1);
            if (values.length != 4 || !VERSION.equals(values[0])) {
                return Optional.empty();
            }
            long projectId = Long.parseLong(values[1]);
            long eventId = Long.parseLong(values[2]);
            Instant issuedAt = Instant.ofEpochSecond(Long.parseLong(values[3]));
            Instant now = clock.instant();
            if (projectId != expectedProjectId
                || eventId < 0
                || issuedAt.isAfter(now)) {
                return Optional.empty();
            }
            return Optional.of(
                new DecodedCursor(
                    eventId,
                    issuedAt,
                    issuedAt.plus(CURSOR_TTL).isBefore(now)
                )
            );
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }

    public Instant expiresAt() {
        return clock.instant().plus(CURSOR_TTL);
    }

    private String signature(String encodedPayload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                    mac.doFinal(encodedPayload.getBytes(StandardCharsets.UTF_8))
                );
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(
                "Project change cursor HMAC is unavailable",
                exception
            );
        }
    }

    private boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.US_ASCII),
            actual.getBytes(StandardCharsets.US_ASCII)
        );
    }

    public record DecodedCursor(long eventId, Instant issuedAt, boolean expired) {
    }
}
