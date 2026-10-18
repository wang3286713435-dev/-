package com.zhuoyu.delivery.visualization.bimlw.source;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRequest;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator;
import java.lang.reflect.Method;
import java.time.Duration;

/** Reflection bridge confined to test sources for the package-private authority. */
final class ExactSourceGrantTestSupport {

    private ExactSourceGrantTestSupport() {
    }

    static Pair create(Duration ttl) {
        try {
            Class<?> capabilities = Class.forName(
                "com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantCapabilities"
            );
            Method create = capabilities.getDeclaredMethod(
                "create",
                Duration.class
            );
            create.setAccessible(true);
            Object pair = create.invoke(null, ttl);
            Method issuer = pair.getClass().getDeclaredMethod("issuer");
            Method validator = pair.getClass().getDeclaredMethod("validator");
            issuer.setAccessible(true);
            validator.setAccessible(true);
            return new Pair(
                issuer.invoke(pair),
                (ExactSourceGrantValidator) validator.invoke(pair)
            );
        } catch (ReflectiveOperationException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    record Pair(Object issuer, ExactSourceGrantValidator validator) {
        ExactSourceGrant issue(ExactSourceGrantRequest request) {
            try {
                Method issue = issuer.getClass().getDeclaredMethod(
                    "issue",
                    ExactSourceGrantRequest.class
                );
                issue.setAccessible(true);
                return (ExactSourceGrant) issue.invoke(issuer, request);
            } catch (ReflectiveOperationException unavailable) {
                throw new IllegalStateException(unavailable);
            }
        }
    }
}
