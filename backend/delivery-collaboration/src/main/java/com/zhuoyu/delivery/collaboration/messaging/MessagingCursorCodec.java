package com.zhuoyu.delivery.collaboration.messaging;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class MessagingCursorCodec {

    private static final String ALGORITHM = "HmacSHA256";
    private final byte[] secret;
    private final String version;

    @Autowired
    public MessagingCursorCodec(CollaborationMessagingProperties properties) {
        this(properties.getCursorSecret(), properties.getCursorVersion());
    }

    MessagingCursorCodec(String secret, String version) {
        this.secret = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        this.version = version == null ? "" : version.trim();
    }

    public String encode(Cursor cursor) {
        requireConfigured();
        Objects.requireNonNull(cursor, "cursor");
        String payload = String.join(
            "\u0000",
            version,
            Long.toString(cursor.projectId()),
            cursor.conversationId(),
            cursor.memberId(),
            Long.toString(cursor.memberEpisode()),
            cursor.direction().name(),
            Long.toString(cursor.sequence())
        );
        String encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return encoded + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(payload));
    }

    public Cursor decode(
        String token,
        Long expectedProjectId,
        String expectedConversationId,
        String expectedMemberId,
        long expectedMemberEpisode,
        Direction expectedDirection
    ) {
        requireConfigured();
        try {
            int separator = token == null ? -1 : token.indexOf('.');
            if (separator <= 0 || separator != token.lastIndexOf('.')) {
                throw invalid();
            }
            String encoded = token.substring(0, separator);
            String signature = token.substring(separator + 1);
            String payload = new String(
                Base64.getUrlDecoder().decode(encoded),
                StandardCharsets.UTF_8
            );
            byte[] received = Base64.getUrlDecoder().decode(signature);
            if (!MessageDigest.isEqual(sign(payload), received)) {
                throw invalid();
            }
            String[] fields = payload.split("\u0000", -1);
            if (fields.length != 7 || !version.equals(fields[0])) {
                throw invalid();
            }
            Cursor cursor = new Cursor(
                Long.valueOf(fields[1]),
                fields[2],
                fields[3],
                Long.parseLong(fields[4]),
                Direction.valueOf(fields[5]),
                Long.parseLong(fields[6])
            );
            if (!Objects.equals(cursor.projectId(), expectedProjectId)
                || !Objects.equals(cursor.conversationId(), expectedConversationId)
                || !Objects.equals(cursor.memberId(), expectedMemberId)
                || cursor.memberEpisode() != expectedMemberEpisode
                || cursor.direction() != expectedDirection) {
                throw invalid();
            }
            return cursor;
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw invalid();
        }
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is not available", exception);
        }
    }

    private void requireConfigured() {
        if (secret.length < 32 || version.isBlank()) {
            throw new BusinessException(
                "COLLAB_MESSAGING_NOT_CONFIGURED",
                "协同消息安全密钥尚未配置",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(
            "COLLAB_MESSAGE_CURSOR_INVALID",
            "消息游标无效或已不属于当前对话",
            HttpStatus.BAD_REQUEST
        );
    }

    public record Cursor(
        Long projectId,
        String conversationId,
        String memberId,
        long memberEpisode,
        Direction direction,
        long sequence
    ) {
        public Cursor {
            Objects.requireNonNull(projectId, "projectId");
            if (projectId <= 0) throw new IllegalArgumentException("projectId must be positive");
            conversationId = requireText(conversationId, "conversationId");
            memberId = requireText(memberId, "memberId");
            if (memberEpisode <= 0) throw new IllegalArgumentException("memberEpisode must be positive");
            Objects.requireNonNull(direction, "direction");
            if (sequence < 0) throw new IllegalArgumentException("sequence must not be negative");
        }
    }

    public enum Direction {
        BEFORE,
        AFTER,
        CONVERSATIONS,
        CONVERSATION_UPDATES,
        MENTIONS_BEFORE,
        MENTIONS_AFTER
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        String normalized = value.trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException(field + " must not be blank");
        return normalized;
    }
}
