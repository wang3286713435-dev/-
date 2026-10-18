package com.zhuoyu.delivery.visualization.bimlw.domain;

import java.util.Locale;
import java.util.regex.Pattern;

public record BimProviderId(String value) {

    private static final Pattern SAFE_VALUE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{1,63}");

    public BimProviderId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        value = value.trim().toUpperCase(Locale.ROOT);
        if (!SAFE_VALUE.matcher(value).matches()) {
            throw new IllegalArgumentException("providerId has an invalid format");
        }
    }
}
