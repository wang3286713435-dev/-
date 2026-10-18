package com.zhuoyu.delivery.datasteward.filedelivery;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.file-delivery")
public class FileDeliveryProperties {

    private boolean enabled;
    private boolean workerEnabled;
    private Duration signedUrlTtl = Duration.ofMinutes(5);
    private long partSizeBytes = 16L * 1024 * 1024;
    private int maxConcurrentFiles = 1;
    private int maxConcurrentParts = 2;
    private long maxInFlightBytes = 64L * 1024 * 1024;
    private long maxBytesPerSecond;
    private long cacheThresholdBytes = 10L * 1024 * 1024;
    private Duration leaseDuration = Duration.ofMinutes(2);
    private String publicBaseUrl = "https://download.zhuoyusmart.top";
    private String shareSecret;
    private ExtractCodeEncryption extractCodeEncryption = new ExtractCodeEncryption();
    private Duration shareAccessSessionTtl = Duration.ofMinutes(10);
    private Cos cos = new Cos();
    private Quota quota = new Quota();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isWorkerEnabled() {
        return workerEnabled;
    }

    public void setWorkerEnabled(boolean workerEnabled) {
        this.workerEnabled = workerEnabled;
    }

    public Duration getSignedUrlTtl() {
        return signedUrlTtl;
    }

    public void setSignedUrlTtl(Duration signedUrlTtl) {
        if (signedUrlTtl == null || signedUrlTtl.isNegative()
            || signedUrlTtl.isZero() || signedUrlTtl.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("signed URL TTL must be between 1ms and 5m");
        }
        this.signedUrlTtl = signedUrlTtl;
    }

    public long getPartSizeBytes() {
        return partSizeBytes;
    }

    public void setPartSizeBytes(long partSizeBytes) {
        if (partSizeBytes < 5L * 1024 * 1024 || partSizeBytes > 64L * 1024 * 1024) {
            throw new IllegalArgumentException("part size must be between 5MiB and 64MiB");
        }
        this.partSizeBytes = partSizeBytes;
    }

    public int getMaxConcurrentFiles() {
        return maxConcurrentFiles;
    }

    public void setMaxConcurrentFiles(int maxConcurrentFiles) {
        if (maxConcurrentFiles < 1 || maxConcurrentFiles > 4) {
            throw new IllegalArgumentException("max concurrent files must be between 1 and 4");
        }
        this.maxConcurrentFiles = maxConcurrentFiles;
    }

    public int getMaxConcurrentParts() {
        return maxConcurrentParts;
    }

    public void setMaxConcurrentParts(int maxConcurrentParts) {
        if (maxConcurrentParts < 1 || maxConcurrentParts > 4) {
            throw new IllegalArgumentException("max concurrent parts must be between 1 and 4");
        }
        this.maxConcurrentParts = maxConcurrentParts;
    }

    public long getMaxInFlightBytes() {
        return maxInFlightBytes;
    }

    public void setMaxInFlightBytes(long maxInFlightBytes) {
        if (maxInFlightBytes < 16L * 1024 * 1024
            || maxInFlightBytes > 512L * 1024 * 1024) {
            throw new IllegalArgumentException(
                "max in-flight bytes must be between 16MiB and 512MiB"
            );
        }
        this.maxInFlightBytes = maxInFlightBytes;
    }

    public long getMaxBytesPerSecond() {
        return maxBytesPerSecond;
    }

    public long getCacheThresholdBytes() {
        return cacheThresholdBytes;
    }

    public void setCacheThresholdBytes(long cacheThresholdBytes) {
        if (cacheThresholdBytes <= 0L) {
            throw new IllegalArgumentException("cache threshold must be positive");
        }
        this.cacheThresholdBytes = cacheThresholdBytes;
    }

    public void setMaxBytesPerSecond(long maxBytesPerSecond) {
        if (maxBytesPerSecond < 0L
            || (maxBytesPerSecond > 0L && maxBytesPerSecond < 1024L * 1024L)
            || maxBytesPerSecond > 1024L * 1024L * 1024L) {
            throw new IllegalArgumentException(
                "max bytes per second must be zero or between 1MiB and 1GiB"
            );
        }
        this.maxBytesPerSecond = maxBytesPerSecond;
    }

    public void validateTransferLimits() {
        long required = Math.multiplyExact(partSizeBytes, maxConcurrentParts);
        if (required > maxInFlightBytes) {
            throw new IllegalStateException(
                "part size multiplied by concurrent parts exceeds max in-flight bytes"
            );
        }
    }

    public Duration getLeaseDuration() {
        return leaseDuration;
    }

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
            throw new IllegalArgumentException("publicBaseUrl is required");
        }
        String value = publicBaseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (!value.startsWith("https://")) {
            throw new IllegalArgumentException("publicBaseUrl must use HTTPS");
        }
        this.publicBaseUrl = value;
    }

    public String getShareSecret() {
        return shareSecret;
    }

    public void setShareSecret(String shareSecret) {
        this.shareSecret = shareSecret;
    }

    public Duration getShareAccessSessionTtl() {
        return shareAccessSessionTtl;
    }

    public void setShareAccessSessionTtl(Duration shareAccessSessionTtl) {
        if (shareAccessSessionTtl == null || shareAccessSessionTtl.isNegative()
            || shareAccessSessionTtl.isZero()
            || shareAccessSessionTtl.compareTo(Duration.ofMinutes(10)) > 0) {
            throw new IllegalArgumentException("share access session TTL must be between 1ms and 10m");
        }
        this.shareAccessSessionTtl = shareAccessSessionTtl;
    }

    String requireShareSecret() {
        if (shareSecret == null || shareSecret.trim().length() < 32) {
            throw new IllegalStateException("delivery.file-delivery.share-secret is required");
        }
        return shareSecret.trim();
    }

    public ExtractCodeEncryption getExtractCodeEncryption() {
        return extractCodeEncryption;
    }

    public void setExtractCodeEncryption(ExtractCodeEncryption extractCodeEncryption) {
        this.extractCodeEncryption = extractCodeEncryption == null
            ? new ExtractCodeEncryption() : extractCodeEncryption;
    }

    public void setLeaseDuration(Duration leaseDuration) {
        if (leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("lease duration must be positive");
        }
        this.leaseDuration = leaseDuration;
    }

    public Cos getCos() {
        return cos;
    }

    public void setCos(Cos cos) {
        this.cos = cos == null ? new Cos() : cos;
    }

    public Quota getQuota() {
        return quota;
    }

    public void setQuota(Quota quota) {
        this.quota = quota == null ? new Quota() : quota;
    }

    public static class Cos {
        private boolean enabled;
        private String region;
        private String bucket;
        private String prefix = "datahub-file-delivery";
        private String secretId;
        private String secretKey;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region;
        }

        public String getBucket() {
            return bucket;
        }

        public void setBucket(String bucket) {
            this.bucket = bucket;
        }

        public String getPrefix() {
            return prefix;
        }

        public void setPrefix(String prefix) {
            this.prefix = prefix;
        }

        public String getSecretId() {
            return secretId;
        }

        public void setSecretId(String secretId) {
            this.secretId = secretId;
        }

        public String getSecretKey() {
            return secretKey;
        }

        public void setSecretKey(String secretKey) {
            this.secretKey = secretKey;
        }

        boolean hasCompleteCredentials() {
            return hasText(region) && hasText(bucket) && hasText(prefix)
                && hasText(secretId) && hasText(secretKey);
        }

        private static boolean hasText(String value) {
            return value != null && !value.isBlank();
        }
    }

    public static class ExtractCodeEncryption {
        private String activeKeyVersion;
        private Map<String, String> keys = new LinkedHashMap<>();

        public String getActiveKeyVersion() {
            return activeKeyVersion;
        }

        public void setActiveKeyVersion(String activeKeyVersion) {
            this.activeKeyVersion = activeKeyVersion;
        }

        public Map<String, String> getKeys() {
            return keys;
        }

        public void setKeys(Map<String, String> keys) {
            this.keys = keys == null ? new LinkedHashMap<>() : new LinkedHashMap<>(keys);
        }
    }

    public static class Quota {
        private long hardLimitBytes = 200L * 1024 * 1024 * 1024;
        private long cleanupTriggerBytes = 180L * 1024 * 1024 * 1024;
        private long cleanupTargetBytes = 160L * 1024 * 1024 * 1024;

        public long getHardLimitBytes() {
            return hardLimitBytes;
        }

        public void setHardLimitBytes(long hardLimitBytes) {
            this.hardLimitBytes = positive(hardLimitBytes, "hardLimitBytes");
            validateOrdering();
        }

        public long getCleanupTriggerBytes() {
            return cleanupTriggerBytes;
        }

        public void setCleanupTriggerBytes(long cleanupTriggerBytes) {
            this.cleanupTriggerBytes = positive(cleanupTriggerBytes, "cleanupTriggerBytes");
            validateOrdering();
        }

        public long getCleanupTargetBytes() {
            return cleanupTargetBytes;
        }

        public void setCleanupTargetBytes(long cleanupTargetBytes) {
            this.cleanupTargetBytes = positive(cleanupTargetBytes, "cleanupTargetBytes");
            validateOrdering();
        }

        private void validateOrdering() {
            if (cleanupTargetBytes > cleanupTriggerBytes || cleanupTriggerBytes > hardLimitBytes) {
                throw new IllegalArgumentException("quota must satisfy target <= trigger <= hard limit");
            }
        }

        private static long positive(long value, String name) {
            if (value <= 0L) {
                throw new IllegalArgumentException(name + " must be positive");
            }
            return value;
        }
    }
}
