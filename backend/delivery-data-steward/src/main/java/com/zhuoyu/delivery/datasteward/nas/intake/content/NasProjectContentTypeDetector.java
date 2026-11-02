package com.zhuoyu.delivery.datasteward.nas.intake.content;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/**
 * Content hints for all-file NAS intake, based on at most one bounded prefix.
 * This component does not validate documents, scan malware, or approve publication.
 * It deliberately has no file-name input or extension allowlist.
 */
public final class NasProjectContentTypeDetector {
    public static final int MAX_PREFIX_BYTES = 8192;

    /**
     * {@code archiveOnly} requests an additional prohibition on executing or embedding
     * the original. It does not reject storage or authorized download. A false value
     * is NOT a SAFE verdict or permission to preview: full scanning and controlled
     * rendering policy remain the caller's responsibility. {@code empty} describes
     * byte length, not whether a document contains visible content.
     */
    public record DetectedContent(String contentType, boolean empty, boolean archiveOnly) { }

    /**
     * Consumes up to 8192 bytes, or declaredSize + 1 for a small source (at most 8193).
     * The extra byte checks EOF only for small sources. Large-source size and content
     * after the prefix are not verified. Never closes or resets the caller's stream;
     * callers that subsequently upload/hash must arrange their own prefix replay.
     * Byte bounds are not a wall-clock deadline for an arbitrary blocking stream.
     *
     * @throws IllegalArgumentException if declaredSize is negative
     * @throws IOException if the bytes read contradict the declared size, or reading fails
     */
    public DetectedContent detect(InputStream source, long declaredSize) throws IOException {
        Objects.requireNonNull(source, "source");
        int expected = expectedPrefixLength(declaredSize);
        int readLimit = expected + (declaredSize <= MAX_PREFIX_BYTES ? 1 : 0);
        byte[] prefix = source.readNBytes(readLimit);
        if (prefix.length != expected) {
            throw new IOException("NAS_CONTENT_SIZE_MISMATCH");
        }
        return detectPrefix(prefix, declaredSize);
    }

    /**
     * Classifies an already captured prefix without retaining or modifying it.
     * Requires exactly min(declaredSize, 8192) bytes. This overload cannot check EOF;
     * the caller must bind prefix and size to the same source generation. A text/plain
     * hint describes the prefix only, including a possible trailing partial UTF-8
     * character when more source bytes exist. It never claims the whole file is UTF-8.
     */
    public DetectedContent detectPrefix(byte[] prefix, long declaredSize) {
        Objects.requireNonNull(prefix, "prefix");
        if (prefix.length != expectedPrefixLength(declaredSize)) {
            throw new IllegalArgumentException("NAS_CONTENT_PREFIX_LENGTH_MISMATCH");
        }
        if (declaredSize == 0) return result("application/octet-stream", true, false);

        if (magic(prefix, "7f454c46")) return result("application/x-elf", false, true);
        if (magic(prefix, "4d5a")) return result("application/x-dosexec", false, true);
        if (magic(prefix, "feedface", "cefaedfe", "feedfacf", "cffaedfe")) {
            return result("application/x-mach-binary", false, true);
        }
        if (magic(prefix, "255044462d")) return result("application/pdf", false, false);
        if (magic(prefix, "89504e470d0a1a0a")) return result("image/png", false, false);
        if (magic(prefix, "ffd8ff")) return result("image/jpeg", false, false);
        if (magic(prefix, "474946383761", "474946383961")) return result("image/gif", false, false);
        if (matches(prefix, 0, "52494646") && matches(prefix, 8, "57454250")) {
            return result("image/webp", false, false);
        }
        if (magic(prefix, "49492a00", "4d4d002a")) return result("image/tiff", false, false);
        if (magic(prefix, "504b0304", "504b0506", "504b0708")) return result("application/zip", false, true);
        if (magic(prefix, "53514c69746520666f726d6174203300")) {
            return result("application/vnd.sqlite3", false, true);
        }
        if (magic(prefix, "1f8b08")) return result("application/gzip", false, true);
        if (magic(prefix, "377abcaf271c")) return result("application/x-7z-compressed", false, true);
        if (magic(prefix, "526172211a0700", "526172211a070100")) return result("application/vnd.rar", false, true);

        String text = textPrefix(prefix, declaredSize <= MAX_PREFIX_BYTES);
        return text == null ? result("application/octet-stream", false, true)
                : result("text/plain", false, hasActiveTextPrefix(text));
    }

    private static int expectedPrefixLength(long size) {
        if (size < 0) throw new IllegalArgumentException("NAS_CONTENT_NEGATIVE_SIZE");
        return (int) Math.min(size, MAX_PREFIX_BYTES);
    }

    private static DetectedContent result(String mime, boolean empty, boolean archiveOnly) {
        return new DetectedContent(mime, empty, archiveOnly);
    }

    private static boolean magic(byte[] bytes, String... signatures) {
        for (String signature : signatures) if (matches(bytes, 0, signature)) return true;
        return false;
    }

    private static boolean matches(byte[] bytes, int offset, String signature) {
        byte[] expected = HexFormat.of().parseHex(signature);
        if (bytes.length - offset < expected.length) return false;
        for (int i = 0; i < expected.length; i++) if (bytes[offset + i] != expected[i]) return false;
        return true;
    }

    private static String textPrefix(byte[] prefix, boolean endOfInput) {
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        CharBuffer output = CharBuffer.allocate(prefix.length);
        var decoded = decoder.decode(ByteBuffer.wrap(prefix), output, endOfInput);
        if (decoded.isError() || decoded.isOverflow()) return null;
        output.flip();
        String text = output.toString();
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            if (Character.isISOControl(value) && value != '\t' && value != '\n'
                    && value != '\r' && value != '\f') return null;
        }
        return text;
    }

    private static boolean hasActiveTextPrefix(String text) {
        String value = text.toLowerCase(Locale.ROOT);
        int start = skipLeadingSpaceAndBom(value, 0);
        if (value.startsWith("#!", start)) return true;
        // Only inspect recognizable leading syntax. No XML/HTML parser or container extraction.
        while (value.startsWith("<!--", start)) {
            int end = value.indexOf("-->", start + 4);
            if (end < 0) return true; // An incomplete markup prefix cannot clear this extra restriction.
            start = skipLeadingSpaceAndBom(value, end + 3);
        }
        for (String token : new String[] {"<!doctype html", "<?xml", "<html", "<svg", "<script"}) {
            if (value.startsWith(token, start)) {
                int end = start + token.length();
                if (end == value.length() || Character.isWhitespace(value.charAt(end))
                        || ">/?".indexOf(value.charAt(end)) >= 0) return true;
            }
        }
        return false;
    }

    private static int skipLeadingSpaceAndBom(String value, int start) {
        while (start < value.length() && (Character.isWhitespace(value.charAt(start))
                || value.charAt(start) == '\ufeff')) start++;
        return start;
    }
}
