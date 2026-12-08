package com.zhuoyu.delivery.visualization.bimlw.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** An optional launch-bound switch for closing intake while the existing queue drains. */
record BimLwMacIntakeGate(String path, String sha256) {
    boolean open() {
        if (path == null && sha256 == null) return true;
        if (path == null || sha256 == null || !sha256.matches("[0-9a-f]{64}")) return false;
        try {
            Path file = Path.of(path);
            Path parent = file.getParent();
            if (!file.isAbsolute() || parent == null || !file.equals(file.normalize()) || !parent.equals(parent.toRealPath())
                || !Files.getPosixFilePermissions(parent).equals(PosixFilePermissions.fromString("rwx------"))
                || !Files.isRegularFile(file, NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(file, NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rw-------"))
                || !Files.getOwner(file, NOFOLLOW_LINKS).equals(Files.getOwner(parent))) return false;
            try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                byte[] bytes = in.readNBytes(65);
                return bytes.length > 0 && bytes.length <= 64 && sha256.equals(
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            }
        } catch (IOException | NoSuchAlgorithmException | IllegalArgumentException invalid) {
            return false;
        }
    }
}
