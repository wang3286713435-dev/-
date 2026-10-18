package com.zhuoyu.delivery.app.bimlw;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Objects;

/** Generates opaque, process-local recovery owners and 256-bit fences. */
final class BimLwV2RecoveryIdentityGenerator {

    private static final HexFormat LOWER_HEX = HexFormat.of();

    private final SecureRandom random;

    BimLwV2RecoveryIdentityGenerator() {
        this(new SecureRandom());
    }

    BimLwV2RecoveryIdentityGenerator(SecureRandom random) {
        this.random = Objects.requireNonNull(random, "random");
    }

    String nextLeaseOwner() {
        return "bim-lw-v2-recovery-" + nextHex(16);
    }

    String nextFencingToken() {
        return nextHex(32);
    }

    private String nextHex(int bytes) {
        byte[] value = new byte[bytes];
        random.nextBytes(value);
        return LOWER_HEX.formatHex(value);
    }
}
