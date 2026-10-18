package com.zhuoyu.delivery.datasteward.filedelivery;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

final class CloudCacheObjectKey {

    private static final Pattern SAFE_PREFIX = Pattern.compile(
        "[A-Za-z0-9][A-Za-z0-9/_-]{0,190}"
    );
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private CloudCacheObjectKey() {
    }

    static String forCache(String configuredPrefix, UUID cacheId, String checksum) {
        String prefix = normalizePrefix(configuredPrefix);
        UUID safeCacheId = Objects.requireNonNull(cacheId, "cacheId");
        String safeChecksum = Objects.requireNonNull(checksum, "checksum")
            .trim()
            .toLowerCase(Locale.ROOT);
        if (!SHA256.matcher(safeChecksum).matches()) {
            throw new IllegalArgumentException("checksum must be SHA-256");
        }
        return prefix + "/v1/" + safeChecksum.substring(0, 2) + "/" + safeCacheId;
    }

    static String normalizePrefix(String configuredPrefix) {
        String prefix = Objects.requireNonNull(configuredPrefix, "configuredPrefix").trim();
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        if (prefix.isBlank()
            || !SAFE_PREFIX.matcher(prefix).matches()
            || prefix.startsWith("/")
            || prefix.contains("//")
            || prefix.contains("..")) {
            throw new IllegalArgumentException("COS cache prefix is invalid");
        }
        return prefix;
    }
}
