package com.zhuoyu.delivery.datasteward.storage.port;

import java.util.Objects;

/** Opaque source-read credential. Its raw value is never printable. */
final class ExactSourceTicket {

    private final String encoded;

    ExactSourceTicket(String encoded) {
        this.encoded = Objects.requireNonNull(encoded, "encoded");
    }

    String encodedForValidation() {
        return encoded;
    }

    @Override
    public String toString() {
        return "ExactSourceTicket[<redacted>]";
    }
}
