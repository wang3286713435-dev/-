package com.zhuoyu.delivery.datasteward.storage.port;

import java.time.Duration;

/** Test-source-only access to the package-private in-process authority. */
public final class ExactSourceGrantTestSupport {

    private ExactSourceGrantTestSupport() {
    }

    public static Pair create(Duration timeToLive) {
        ExactSourceGrantCapabilities.Pair pair =
            ExactSourceGrantCapabilities.create(timeToLive);
        return new Pair(new Issuer(pair.issuer()), pair.validator());
    }

    public record Pair(Issuer issuer, ExactSourceGrantValidator validator) {
    }

    public static final class Issuer {
        private final InProcessExactSourceGrantAuthority authority;

        private Issuer(InProcessExactSourceGrantAuthority authority) {
            this.authority = authority;
        }

        public ExactSourceGrant issue(ExactSourceGrantRequest request) {
            return authority.issue(request);
        }
    }
}
