package com.zhuoyu.delivery.collaboration.testsupport;

import java.security.SecureRandom;
import java.util.HexFormat;

public final class H2MySqlFunctions {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private H2MySqlFunctions() {
    }

    public static String hex(byte[] value) {
        return value == null ? null : HexFormat.of().formatHex(value);
    }

    public static byte[] randomBytes(int length) {
        byte[] value = new byte[length];
        SECURE_RANDOM.nextBytes(value);
        return value;
    }
}
