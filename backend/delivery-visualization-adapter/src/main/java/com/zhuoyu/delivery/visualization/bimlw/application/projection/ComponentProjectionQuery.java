package com.zhuoyu.delivery.visualization.bimlw.application.projection;

/** One bounded, cursor-based query against an immutable projection snapshot. */
public record ComponentProjectionQuery(
    String searchText,
    int pageSize,
    String cursor
) {
    public ComponentProjectionQuery {
        if (pageSize < 1 || pageSize > 200) {
            throw new IllegalArgumentException(
                "pageSize must be between 1 and 200"
            );
        }
        searchText = searchText == null ? "" : searchText.trim();
        if (searchText.length() > 256) {
            throw new IllegalArgumentException("searchText is too long");
        }
        if (cursor != null && cursor.isBlank()) {
            throw new IllegalArgumentException("cursor must not be blank");
        }
        if (cursor != null && cursor.length() > 4096) {
            throw new IllegalArgumentException("cursor is too long");
        }
    }
}
