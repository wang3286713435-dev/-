package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import java.util.List;
import java.util.Objects;

public record ComponentProjectionPage(
    List<ComponentProjectionSnapshot.Component> items,
    String nextCursor,
    boolean hasMore,
    long total
) {
    public ComponentProjectionPage {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (total < 0L) {
            throw new IllegalArgumentException("total must not be negative");
        }
        if (hasMore != (nextCursor != null)) {
            throw new IllegalArgumentException(
                "nextCursor must be present exactly when hasMore is true"
            );
        }
    }
}
