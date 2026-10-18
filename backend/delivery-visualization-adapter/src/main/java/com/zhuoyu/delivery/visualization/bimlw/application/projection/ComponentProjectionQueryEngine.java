package com.zhuoyu.delivery.visualization.bimlw.application.projection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Pure in-memory query engine for one immutable component snapshot. */
public final class ComponentProjectionQueryEngine {
    private final ComponentProjectionCursorCodec cursorCodec;

    public ComponentProjectionQueryEngine(
        ComponentProjectionCursorCodec cursorCodec
    ) {
        this.cursorCodec = Objects.requireNonNull(cursorCodec, "cursorCodec");
    }

    public ComponentProjectionPage query(
        ComponentProjectionSnapshot snapshot,
        ComponentProjectionQuery query
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(query, "query");
        String normalizedSearch = normalize(query.searchText());
        List<ComponentProjectionSnapshot.Component> matches =
            snapshot.components().stream()
                .filter(component -> matches(component, normalizedSearch))
                .toList();
        String queryFingerprint = fingerprint(
            snapshot,
            normalizedSearch,
            query.pageSize()
        );
        long offset = query.cursor() == null
            ? 0L
            : cursorCodec.decode(
                query.cursor(),
                snapshot.artifactSetDigest(),
                snapshot.projectionVersion(),
                queryFingerprint
            );
        if (offset > matches.size()) {
            throw new ComponentProjectionCursorException();
        }
        int from = Math.toIntExact(offset);
        int to = Math.toIntExact(
            Math.min((long) matches.size(), offset + query.pageSize())
        );
        boolean hasMore = to < matches.size();
        String nextCursor = hasMore
            ? cursorCodec.encode(
                to,
                snapshot.artifactSetDigest(),
                snapshot.projectionVersion(),
                queryFingerprint
            )
            : null;
        return new ComponentProjectionPage(
            matches.subList(from, to),
            nextCursor,
            hasMore,
            matches.size()
        );
    }

    private static boolean matches(
        ComponentProjectionSnapshot.Component component,
        String search
    ) {
        if (search.isEmpty()) return true;
        return contains(component.name(), search)
            || contains(component.floor(), search)
            || contains(component.category(), search)
            || contains(component.type(), search)
            || contains(component.platformLocator(), search);
    }

    private static boolean contains(String value, String search) {
        return value != null && normalize(value).contains(search);
    }

    private static String fingerprint(
        ComponentProjectionSnapshot snapshot,
        String normalizedSearch,
        int pageSize
    ) {
        MessageDigest digest = sha256();
        update(digest, normalizedSearch);
        update(digest, Integer.toString(pageSize));
        for (
            ComponentProjectionSnapshot.Component component
                : snapshot.components()
        ) {
            update(digest, Long.toString(component.localId()));
            update(digest, component.name());
            update(digest, component.floor());
            update(digest, component.category());
            update(digest, component.type());
            update(digest, component.platformLocator());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void update(MessageDigest digest, String value) {
        byte[] bytes = value == null
            ? new byte[0]
            : value.getBytes(StandardCharsets.UTF_8);
        digest.update(
            Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII)
        );
        digest.update((byte) ':');
        digest.update(bytes);
        digest.update((byte) '\n');
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
            .trim()
            .toLowerCase(Locale.ROOT);
    }
}
