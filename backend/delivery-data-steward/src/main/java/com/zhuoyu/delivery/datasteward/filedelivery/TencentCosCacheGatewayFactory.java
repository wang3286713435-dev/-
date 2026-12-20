package com.zhuoyu.delivery.datasteward.filedelivery;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Builds a dedicated Tencent COS cache gateway from an external credentials properties file. */
public final class TencentCosCacheGatewayFactory {

    private TencentCosCacheGatewayFactory() {
    }

    public static CloudCacheGateway createFromCredentialsFile(Path credentialsFile, String prefixOverride)
        throws IOException {
        if (credentialsFile == null) {
            throw new IllegalArgumentException("COS credentials file path must not be null");
        }
        Properties raw = new Properties();
        try (InputStream input = Files.newInputStream(credentialsFile)) {
            raw.load(input);
        }
        String region = readValue(raw, "delivery.file-delivery.cos.region", "region");
        String bucket = readValue(raw, "delivery.file-delivery.cos.bucket", "bucket");
        String secretId = readValue(raw, "delivery.file-delivery.cos.secret-id", "secret-id");
        String secretKey = readValue(raw, "delivery.file-delivery.cos.secret-key", "secret-key");
        String filePrefix = readValue(raw, "delivery.file-delivery.cos.prefix", "prefix");
        String resolvedPrefix = prefixOverride != null && !prefixOverride.isBlank()
            ? prefixOverride.trim()
            : (filePrefix != null && !filePrefix.isBlank() ? filePrefix.trim() : "viewer-preview");

        FileDeliveryProperties props = new FileDeliveryProperties();
        props.setEnabled(true);
        props.getCos().setEnabled(true);
        props.getCos().setRegion(requireValue(region, "region"));
        props.getCos().setBucket(requireValue(bucket, "bucket"));
        props.getCos().setSecretId(requireValue(secretId, "secret-id"));
        props.getCos().setSecretKey(requireValue(secretKey, "secret-key"));
        props.getCos().setPrefix(resolvedPrefix);
        return TencentCosCacheGateway.create(props);
    }

    private static String readValue(Properties properties, String prefixedKey, String bareKey) {
        String value = properties.getProperty(prefixedKey);
        if (value == null || value.isBlank()) {
            value = properties.getProperty(bareKey);
        }
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String requireValue(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required COS setting: " + fieldName);
        }
        return value;
    }
}
