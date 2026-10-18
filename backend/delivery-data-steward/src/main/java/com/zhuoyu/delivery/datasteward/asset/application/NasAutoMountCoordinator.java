package com.zhuoyu.delivery.datasteward.asset.application;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class NasAutoMountCoordinator {

    private static final Set<PosixFilePermission> FORBIDDEN_HELPER_PERMISSIONS = Set.of(
        PosixFilePermission.GROUP_WRITE,
        PosixFilePermission.OTHERS_WRITE
    );

    private final NasMountCommandRunner commandRunner;
    private final LongSupplier nanoTime;
    private long lastAttemptNanos = -1L;

    @Value("${delivery.asset.nas-auto-mount.enabled:false}")
    private boolean enabled;

    @Value("${delivery.asset.nas-auto-mount.helper-path:}")
    private String helperPath;

    @Value("${delivery.asset.nas-auto-mount.timeout-ms:30000}")
    private long timeoutMs;

    @Value("${delivery.asset.nas-auto-mount.cooldown-ms:300000}")
    private long cooldownMs;

    @Autowired
    public NasAutoMountCoordinator(NasMountCommandRunner commandRunner) {
        this(commandRunner, System::nanoTime);
    }

    NasAutoMountCoordinator(NasMountCommandRunner commandRunner, LongSupplier nanoTime) {
        this.commandRunner = commandRunner;
        this.nanoTime = nanoTime;
    }

    public synchronized MountResult ensureMounted(List<PathMappingResponse> mappings) {
        List<PathMappingResponse> safeMappings = mappings == null ? List.of() : mappings;
        if (hasReadableRoot(safeMappings)) {
            return new MountResult(true, false, "NAS_ALREADY_MOUNTED");
        }
        if (!enabled) {
            return new MountResult(false, false, "NAS_MOUNT_UNAVAILABLE");
        }

        Path helper = validatedHelper();
        if (helper == null) {
            return new MountResult(false, false, "NAS_MOUNT_HELPER_INVALID");
        }

        long now = nanoTime.getAsLong();
        long cooldownNanos = Duration.ofMillis(Math.max(0L, cooldownMs)).toNanos();
        if (lastAttemptNanos >= 0L && now - lastAttemptNanos < cooldownNanos) {
            return new MountResult(false, false, "NAS_MOUNT_COOLDOWN");
        }
        lastAttemptNanos = now;

        NasMountCommandRunner.RunOutcome outcome = commandRunner.run(
            helper,
            Duration.ofMillis(Math.max(1L, timeoutMs))
        );
        if (outcome == NasMountCommandRunner.RunOutcome.SUCCESS && hasReadableRoot(safeMappings)) {
            return new MountResult(true, true, "NAS_MOUNT_RECOVERED");
        }
        if (outcome == NasMountCommandRunner.RunOutcome.TIMED_OUT) {
            return new MountResult(false, true, "NAS_MOUNT_TIMED_OUT");
        }
        return new MountResult(false, true, "NAS_MOUNT_FAILED");
    }

    private Path validatedHelper() {
        if (helperPath == null || helperPath.isBlank()) {
            return null;
        }
        try {
            Path path = Path.of(helperPath).normalize();
            if (!path.isAbsolute()
                || Files.isSymbolicLink(path)
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || !Files.isExecutable(path)) {
                return null;
            }
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
            if (permissions.stream().anyMatch(FORBIDDEN_HELPER_PERMISSIONS::contains)) {
                return null;
            }
            return path;
        } catch (InvalidPathException | IOException | UnsupportedOperationException | SecurityException exception) {
            return null;
        }
    }

    private boolean hasReadableRoot(List<PathMappingResponse> mappings) {
        return mappings.stream().anyMatch(mapping -> isReadableDirectory(mapping == null ? null : mapping.nasPath()));
    }

    private boolean isReadableDirectory(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return false;
        }
        try {
            Path path = Path.of(rawPath);
            return Files.isDirectory(path) && Files.isReadable(path);
        } catch (InvalidPathException | SecurityException exception) {
            return false;
        }
    }

    public record MountResult(boolean reachable, boolean attempted, String outcomeCode) {
    }
}
