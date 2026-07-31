package com.zhuoyu.delivery.mobile.messaging;

import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class MobileMessagingCursorCodec {

    private static final String ALGORITHM = "HmacSHA256";
    private static final String FIELD_SEPARATOR = "\u0000";
    private final byte[] secret;
    private final String version;

    @Autowired
    public MobileMessagingCursorCodec(CollaborationMessagingProperties properties) {
        this(properties.getCursorSecret(), properties.getCursorVersion() + "-mobile");
    }

    MobileMessagingCursorCodec(String secret, String version) {
        this.secret = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        this.version = version == null ? "" : version.trim();
    }

    public String encode(Cursor cursor) {
        requireConfigured();
        Objects.requireNonNull(cursor, "cursor");
        List<String> fields = new ArrayList<>();
        fields.add(version);
        fields.add(cursor.kind().name());
        fields.add(Long.toString(cursor.userId()));
        fields.add(Long.toString(cursor.accountAuthVersion()));
        fields.add(encoded(cursor.membershipFingerprint()));
        fields.add(Long.toString(cursor.sortEpochMillis()));
        fields.add(encoded(cursor.sortProjectId()));
        fields.add(encoded(cursor.sortResourceId()));
        fields.add(Integer.toString(cursor.projectCursors().size()));
        cursor.projectCursors().entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> {
                fields.add(encoded(entry.getKey()));
                fields.add(encoded(entry.getValue()));
            });
        String payload = String.join(FIELD_SEPARATOR, fields);
        return encoded(payload) + "." + encoded(sign(payload));
    }

    public Cursor decode(
        String token,
        Kind expectedKind,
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
            String[] fields = payload.split(FIELD_SEPARATOR, -1);
            if (fields.length < 9 || !version.equals(fields[0])) {
                throw invalid();
            }
            int cursorCount = Integer.parseInt(fields[8]);
            if (cursorCount < 0 || fields.length != 9 + (cursorCount * 2)) {
                throw invalid();
            }
            Map<String, String> projectCursors = new LinkedHashMap<>();
            for (int index = 0; index < cursorCount; index++) {
                projectCursors.put(
                    decoded(fields[9 + (index * 2)]),
                    decoded(fields[10 + (index * 2)])
                );
            }
            Cursor cursor = new Cursor(
                Kind.valueOf(fields[1]),
                Long.valueOf(fields[2]),
                Long.parseLong(fields[3]),
                decoded(fields[4]),
                Long.parseLong(fields[5]),
                decoded(fields[6]),
                decoded(fields[7]),
                projectCursors
            );
            if (cursor.kind() != expectedKind
                || !Objects.equals(cursor.userId(), expectedUserId)
                || cursor.accountAuthVersion() != expectedAuthVersion
                || !Objects.equals(
                    cursor.membershipFingerprint(),
                    expectedMembershipFingerprint
                )) {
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
                "MOBILE_MESSAGING_NOTIFICATION_UNAVAILABLE",
                "移动消息安全密钥尚未配置",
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
            "MOBILE_MESSAGING_CURSOR_INVALID",
            "消息游标无效或项目权限已发生变化",
            HttpStatus.BAD_REQUEST
        );
    }

    public record Cursor(
        Kind kind,
        Long userId,
        long accountAuthVersion,
        String membershipFingerprint,
        long sortEpochMillis,
        String sortProjectId,
        String sortResourceId,
        Map<String, String> projectCursors
    ) {
        public Cursor {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(userId, "userId");
            if (userId <= 0 || accountAuthVersion <= 0 || sortEpochMillis < 0) {
                throw new IllegalArgumentException("cursor numeric fields are invalid");
            }
            membershipFingerprint = Objects.requireNonNull(
                membershipFingerprint,
                "membershipFingerprint"
            );
            sortProjectId = Objects.toString(sortProjectId, "");
            sortResourceId = Objects.toString(sortResourceId, "");
            projectCursors = Map.copyOf(Objects.requireNonNull(projectCursors, "projectCursors"));
        }
    }

    public enum Kind {
        INBOX_HISTORY,
        INBOX_UPDATES,
        MENTION_HISTORY,
        MENTION_UPDATES
    }
}
