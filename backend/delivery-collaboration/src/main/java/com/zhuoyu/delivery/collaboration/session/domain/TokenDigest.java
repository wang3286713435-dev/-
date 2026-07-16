package com.zhuoyu.delivery.collaboration.session.domain;

import java.util.Objects;

/**
 * A SHA-256 digest of an opaque collaboration credential. Repositories accept
 * this type instead of raw tokens so persistence APIs cannot be confused with
 * credential-issuing APIs.
 */
public record TokenDigest(String value) {

    public TokenDigest {
        Objects.requireNonNull(value, "value");
    }
}
