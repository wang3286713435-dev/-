package com.zhuoyu.delivery.datasteward.officepreview;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/** Identity of immutable source bytes, separate from the generated PDF digest. */
public record OfficePreviewSource(long projectId, long fileId, long revisionId,
    String checksum, long sizeBytes, String extension) {
    public OfficePreviewSource {
        if (projectId <= 0 || fileId <= 0 || revisionId <= 0 || sizeBytes < 0
            || checksum == null || !checksum.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid Office source identity");
        }
        extension = extension == null ? "" : extension.toLowerCase(Locale.ROOT).replaceFirst("^\\.", "");
        if (!Set.of("doc", "docx", "xls", "xlsx", "ppt", "pptx").contains(extension)) {
            throw new IllegalArgumentException("Unsupported Office format");
        }
    }
    public String key(String engineProfile) {
        if (engineProfile == null || !engineProfile.matches("[a-zA-Z0-9./_-]{1,100}")) {
            throw new IllegalArgumentException("Invalid conversion profile");
        }
        return digest((projectId + ":" + fileId + ":" + revisionId + ":" + checksum
            + ":" + sizeBytes + ":" + extension + ":" + engineProfile).getBytes(StandardCharsets.UTF_8));
    }
    static String digest(byte[] bytes) { return HexFormat.of().formatHex(sha256().digest(bytes)); }
    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
