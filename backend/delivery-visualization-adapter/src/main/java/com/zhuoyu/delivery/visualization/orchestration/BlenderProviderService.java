package com.zhuoyu.delivery.visualization.orchestration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;

@Service
public class BlenderProviderService {

    private static final Duration CACHE_DURATION = Duration.ofSeconds(30);

    private final BlenderProperties properties;
    private volatile ProbeResult cached;
    private volatile Instant cachedAt;

    public BlenderProviderService(BlenderProperties properties) {
        this.properties = properties;
    }

    public ProbeResult status() {
        Instant now = Instant.now();
        ProbeResult current = cached;
        if (current != null && cachedAt != null && cachedAt.plus(CACHE_DURATION).isAfter(now)) {
            return current;
        }
        synchronized (this) {
            if (cached != null && cachedAt != null && cachedAt.plus(CACHE_DURATION).isAfter(now)) {
                return cached;
            }
            cached = probe();
            cachedAt = now;
            return cached;
        }
    }

    public Path requireExecutable() {
        ProbeResult result = status();
        if (!result.available()) {
            throw BlenderWorkerException.notConfigured();
        }
        return Path.of(properties.getExecutable()).toAbsolutePath().normalize();
    }

    public BlenderProperties properties() {
        return properties;
    }

    private ProbeResult probe() {
        if (!properties.isEnabled() || properties.getExecutable() == null
            || properties.getExecutable().isBlank()) {
            return new ProbeResult(false, null, "NOT_CONFIGURED");
        }
        Path executable;
        try {
            executable = Path.of(properties.getExecutable()).toAbsolutePath().normalize();
        } catch (RuntimeException exception) {
            return new ProbeResult(false, null, "NOT_CONFIGURED");
        }
        if (!Files.isRegularFile(executable) || !Files.isExecutable(executable)) {
            return new ProbeResult(false, null, "NOT_CONFIGURED");
        }
        Process process = null;
        try {
            process = new ProcessBuilder(executable.toString(), "--version")
                .redirectErrorStream(true)
                .start();
            boolean finished = process.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new ProbeResult(false, null, "NOT_CONFIGURED");
            }
            String firstLine = new String(process.getInputStream().readNBytes(128)).lines()
                .findFirst().orElse("").trim();
            if (process.exitValue() != 0 || !firstLine.startsWith("Blender ")) {
                return new ProbeResult(false, null, "NOT_CONFIGURED");
            }
            return new ProbeResult(true, firstLine.substring("Blender ".length()).trim(), "AVAILABLE");
        } catch (IOException | InterruptedException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new ProbeResult(false, null, "NOT_CONFIGURED");
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    public record ProbeResult(boolean available, String version, String statusCode) {
    }
}
