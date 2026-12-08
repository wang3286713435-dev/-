package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** The only recovery operation on Docker is a fresh exact-scope absence observation. */
@FunctionalInterface
public interface MacIfcContainerAbsence {
    void requireAbsent(Path socket, String socketIdentity, String daemonId, String scopeHash, String markerHash, List<String> ids)
        throws IOException;

    static MacIfcContainerAbsence usingNode(Path node, Path verifier, String verifierSha256, String stageSha256) {
        var json = new ObjectMapper();
        return (socket, identity, daemon, scope, marker, ids) -> {
            if (!node.isAbsolute() || !node.equals(node.toRealPath()) || !Files.isExecutable(node)) {
                throw new IOException("Mac recovery runtime unavailable");
            }
            requireSource(verifier, verifierSha256);
            requireSource(verifier.resolveSibling("stage.cjs"), stageSha256);
            var input = new LinkedHashMap<String,Object>();
            input.put("socket", socket.toString());
            input.put("socketIdentity", identity);
            input.put("daemonId", daemon);
            input.put("scopeHash", scope);
            input.put("markerHash", marker);
            input.put("ids", List.copyOf(ids));
            var builder = new ProcessBuilder(node.toString(), verifier.toString()).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().clear();
            var child = builder.start();
            try {
                try (var pipe = child.getOutputStream()) { pipe.write(json.writeValueAsBytes(input)); }
                if (!child.waitFor(18, TimeUnit.SECONDS) || child.exitValue() != 0) throw new IOException("Mac container absence unconfirmed");
                try (var response = child.getInputStream()) {
                    if (!new String(response.readNBytes(8), StandardCharsets.US_ASCII).equals("ABSENT\n")) {
                        throw new IOException("Mac container absence unconfirmed");
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Mac recovery interrupted", e);
            } finally {
                if (child.isAlive()) child.destroyForcibly();
            }
        };
    }

    private static void requireSource(Path path, String expected) throws IOException {
        if (!path.isAbsolute() || !path.equals(path.toRealPath()) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            || Files.size(path) > 256L * 1024 || !expected.matches("[0-9a-f]{64}")) throw new IOException("Mac recovery helper pin rejected");
        var mode = Files.getPosixFilePermissions(path);
        if (mode.contains(PosixFilePermission.GROUP_WRITE) || mode.contains(PosixFilePermission.OTHERS_WRITE)) throw new IOException("Mac recovery helper permissions");
        try {
            var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
            if (!expected.equals(sha)) throw new IOException("Mac recovery helper pin rejected");
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
