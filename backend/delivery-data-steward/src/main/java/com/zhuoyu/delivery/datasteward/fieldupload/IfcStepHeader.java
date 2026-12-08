package com.zhuoyu.delivery.datasteward.fieldupload;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/** A bounded header check, not a substitute for parsing and hashing the complete IFC. */
public final class IfcStepHeader {
    public static final int LIMIT_BYTES = 16 * 1024;
    private static final Set<String> IFC_SCHEMAS = Set.of(
        "IFC2X3", "IFC4", "IFC4X1", "IFC4X2", "IFC4X3", "IFC4X3_ADD1", "IFC4X3_ADD2"
    );

    private IfcStepHeader() {}

    public static boolean matches(byte[] bytes) {
        if (bytes == null || bytes.length > LIMIT_BYTES) return false;
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        if (!text.startsWith("ISO-10303-21")) return false;
        var input = new Cursor(text);
        if (!input.take("ISO-10303-21") || !input.take(";") || !input.take("HEADER") || !input.take(";")
            || !input.take("FILE_DESCRIPTION") || !input.headerRecord()
            || !input.take("FILE_NAME") || !input.headerRecord()
            || !input.take("FILE_SCHEMA") || !input.take("(") || !input.take("(")) return false;
        String schema = input.quotedString();
        return schema != null && IFC_SCHEMAS.contains(schema)
            && input.take(")") && input.take(")") && input.take(";")
            && input.take("ENDSEC") && input.take(";") && input.take("DATA") && input.take(";")
            && input.ifcEntityStart();
    }

    private static final class Cursor {
        private final String text;
        private int position;

        private Cursor(String text) { this.text = text; }

        private boolean take(String token) {
            if (!skipTrivia() || !text.startsWith(token, position)) return false;
            position += token.length();
            return true;
        }

        private boolean skipTrivia() {
            while (position < text.length()) {
                char c = text.charAt(position);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') position++;
                else if (text.startsWith("/*", position)) {
                    int end = text.indexOf("*/", position + 2);
                    if (end < 0) return false;
                    position = end + 2;
                } else return true;
            }
            return false;
        }

        private boolean headerRecord() {
            if (!take("(")) return false;
            int depth = 1;
            while (skipTrivia()) {
                char c = text.charAt(position);
                if (c == '\'') {
                    if (quotedString() == null) return false;
                    continue;
                }
                position++;
                switch (c) {
                    case '(' -> {
                        if (++depth > 4) return false;
                    }
                    case ')' -> {
                        if (--depth == 0) return take(";");
                    }
                    case ',', '$', '*' -> { }
                    default -> { return false; }
                }
            }
            return false;
        }

        private boolean ifcEntityStart() {
            if (!take("#")) return false;
            int idStart = position;
            while (position < text.length() && text.charAt(position) >= '0' && text.charAt(position) <= '9') {
                position++;
            }
            if (position == idStart || !take("=") || !take("IFC")) return false;
            int nameStart = position;
            while (position < text.length() && Character.isLetterOrDigit(text.charAt(position))
                && text.charAt(position) <= 0x7f) {
                position++;
            }
            return position != nameStart && take("(");
        }

        private String quotedString() {
            if (!take("'")) return null;
            var value = new StringBuilder();
            while (position < text.length()) {
                char c = text.charAt(position++);
                if (c == '\'') {
                    if (position >= text.length() || text.charAt(position) != '\'') return value.toString();
                    position++;
                }
                if (c < 0x20 || c == 0x7f) return null;
                value.append(c);
            }
            return null;
        }
    }
}
