package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

final class NasCopyCleanupPolicy {
    // A retained observation owns no deletion reservation. Never exclude any issued/leased intent.
    static final String UNISSUED_RETAINED_SQL = """
        (item.status='RETAINED' AND item.intent_digest IS NULL AND item.lease_epoch=0
          AND item.lease_token_digest IS NULL AND item.lease_expires_at IS NULL
          AND item.delete_submitted=0 AND item.delete_acknowledged=0 AND item.absence_confirmed_at IS NULL)
        """;

    static boolean isUnissuedRetained(Map<String, Object> row) {
        if (!"RETAINED".equals(row.get("status"))) return false;
        for (String field : List.of("intent_digest", "lease_token_digest", "lease_expires_at", "absence_confirmed_at"))
            if (!row.containsKey(field) || row.get(field) != null) return false;
        for (String field : List.of("lease_epoch", "delete_submitted", "delete_acknowledged")) {
            if (!(row.get(field) instanceof Number number)) return false;
            try { if (new java.math.BigDecimal(number.toString()).longValueExact() != 0) return false; }
            catch (NumberFormatException | ArithmeticException invalid) { return false; }
        }
        return true;
    }
    enum ItemState { READY, RETAINED, DELETE_REQUESTED, OUTCOME_UNKNOWN, ABSENT_CONFIRMED, FAILED }

    private NasCopyCleanupPolicy() { }

    static String requireExactVersion(String version) {
        require(version != null && !version.isBlank() && version.length() <= 128
            && !version.equalsIgnoreCase("null")
            && !version.regionMatches(true, 0, "etag:", 0, 5)
            && version.chars().allMatch(value -> value >= 33 && value <= 126),
            "NAS_COPY_EXACT_VERSION_REQUIRED");
        return version;
    }

    static String identityDigest(String provider, String bucket, String key, String version) {
        requireTuple(provider, bucket, key);
        requireExactVersion(version);
        try {
            byte[] canonical = new ObjectMapper().writeValueAsBytes(List.of(provider, bucket, key, version));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (Exception rejected) {
            throw rejected("NAS_COPY_IDENTITY_INVALID");
        }
    }

    static String keyDigest(String provider, String bucket, String key) {
        requireTuple(provider, bucket, key);
        String tuple = "nas-copy-key-v1|" + utf8Length(provider) + ":" + provider
            + "|" + utf8Length(bucket) + ":" + bucket + "|" + utf8Length(key) + ":" + key;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(tuple.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception rejected) {
            throw rejected("NAS_COPY_IDENTITY_INVALID");
        }
    }

    private static int utf8Length(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }

    private static void requireTuple(String provider, String bucket, String key) {
        require("MINIO".equals(provider) && bucket != null
            && bucket.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,254}")
            && key != null && !key.isBlank() && key.length() <= 1024
            && StandardCharsets.UTF_8.newEncoder().canEncode(key)
            && utf8Length(key) <= 1024, "NAS_COPY_IDENTITY_INVALID");
    }

    static ItemState afterDeleteReply(ItemState previous, boolean exactAbsenceConfirmed) {
        require(previous == ItemState.DELETE_REQUESTED || previous == ItemState.OUTCOME_UNKNOWN,
            "NAS_COPY_INTENT_REQUIRED");
        return exactAbsenceConfirmed ? ItemState.ABSENT_CONFIRMED : ItemState.OUTCOME_UNKNOWN;
    }

    static void require(boolean accepted, String code) {
        if (!accepted) throw rejected(code);
    }

    static BusinessException rejected(String code) {
        return new BusinessException(code, "副本清理条件已变化或尚未满足，本次保留对象。", HttpStatus.CONFLICT);
    }
}
