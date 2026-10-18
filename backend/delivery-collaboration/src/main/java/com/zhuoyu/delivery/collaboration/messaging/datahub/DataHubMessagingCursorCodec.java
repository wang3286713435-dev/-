package com.zhuoyu.delivery.collaboration.messaging.datahub;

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
public final class DataHubMessagingCursorCodec {

    private static final String ALGORITHM = "HmacSHA256";
    private static final String SEPARATOR = "\u0000";
    private final byte[] secret;
    private final String version;

    @Autowired
    public DataHubMessagingCursorCodec(CollaborationMessagingProperties properties) {
        this(properties.getCursorSecret(), properties.getCursorVersion() + "-datahub");
    }

    DataHubMessagingCursorCodec(String secret, String version) {
        this.secret = Objects.toString(secret, "").getBytes(StandardCharsets.UTF_8);
        this.version = Objects.toString(version, "").trim();
    }

    public String encode(Marker marker) {
        requireConfigured();
        Objects.requireNonNull(marker, "marker");
        String payload = String.join(
            SEPARATOR,
            version,
            Long.toString(marker.userId()),
            Long.toString(marker.authVersion()),
            encoded(marker.membershipFingerprint()),
            Long.toString(marker.sortEpochMillis()),
            Long.toString(marker.sortProjectId()),
            encoded(marker.sortConversationId())
        );
        return encoded(payload) + "." + encoded(sign(payload));
    }

    public Marker decode(
        String token,
        Long expectedUserId,
        long expectedAuthVersion,
        String expectedMembershipFingerprint
    ) {
        requireConfigured();
        try {
            int separator = token == null ? -1 : token.indexOf('.');
            if (separator <= 0 || separator != token.lastIndexOf('.')) {
                throw invalid();
            }
            String payload = decoded(token.substring(0, separator));
            byte[] received = Base64.getUrlDecoder().decode(token.substring(separator + 1));
            if (!MessageDigest.isEqual(sign(payload), received)) {
                throw invalid();
            }
            String[] fields = payload.split(SEPARATOR, -1);
            if (fields.length != 7 || !version.equals(fields[0])) {
                throw invalid();
            }
            Marker marker = new Marker(
                Long.valueOf(fields[1]),
                Long.parseLong(fields[2]),
                decoded(fields[3]),
                Long.parseLong(fields[4]),
                Long.valueOf(fields[5]),
                decoded(fields[6])
            );
            if (!Objects.equals(marker.userId(), expectedUserId)
                || marker.authVersion() != expectedAuthVersion
                || !Objects.equals(
                    marker.membershipFingerprint(),
                    expectedMembershipFingerprint
                )) {
                throw invalid();
            }
            return marker;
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
                "CORE_COLLABORATION_MESSAGES_UNAVAILABLE",
                "协同消息摘要暂不可用",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private static String encoded(String value) {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(Objects.toString(value, "").getBytes(StandardCharsets.UTF_8));
    }

    private static String encoded(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String decoded(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static BusinessException invalid() {
        return new BusinessException(
            "CORE_COLLABORATION_MESSAGE_CURSOR_INVALID",
            "消息游标无效或项目权限已发生变化",
            HttpStatus.BAD_REQUEST
        );
    }

    public record Marker(
        Long userId,
        long authVersion,
        String membershipFingerprint,
        long sortEpochMillis,
        Long sortProjectId,
        String sortConversationId
    ) {
        public Marker {
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(membershipFingerprint, "membershipFingerprint");
            Objects.requireNonNull(sortProjectId, "sortProjectId");
            Objects.requireNonNull(sortConversationId, "sortConversationId");
            if (userId <= 0 || authVersion <= 0 || sortEpochMillis < 0 || sortProjectId <= 0) {
                throw new IllegalArgumentException("cursor numeric fields are invalid");
            }
        }
    }
}
