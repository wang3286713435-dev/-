package com.zhuoyu.delivery.collaboration.security.csrf;

import java.time.Instant;

public record IssuedCsrfNonce(String nonce, Instant expiresAt) {
}
