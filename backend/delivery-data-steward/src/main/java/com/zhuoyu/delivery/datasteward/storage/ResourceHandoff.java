package com.zhuoyu.delivery.datasteward.storage;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.core.io.Resource;

/** Closes an opened resource if bookkeeping fails before it reaches its next owner. */
public final class ResourceHandoff {
    private ResourceHandoff() { }

    public static <T> T complete(Resource opened, Supplier<T> handoff) {
        Objects.requireNonNull(opened, "opened");
        Objects.requireNonNull(handoff, "handoff");
        try { return handoff.get(); }
        catch (RuntimeException | Error failure) {
            try { opened.getInputStream().close(); }
            catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }
}
