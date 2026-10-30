package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileMaintenanceStateStoreTest {

    @TempDir Path directory;

    @Test
    void replacingStateDoesNotReplaceTheStableLockOrLetAnotherOwnerEnter() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        Object lockKey;
        var state = new FileMaintenanceStateStore.State(1, UUID.randomUUID().toString(),
            "isolated-owner", FileWorkGate.Mode.QUIESCENT);
        try (var store = new FileMaintenanceStateStore(directory, mapper)) {
            store.save(0, state);
            lockKey = Files.readAttributes(directory.resolve("owner.lock"), BasicFileAttributes.class).fileKey();
            var next = new FileMaintenanceStateStore.State(2, state.runId(), state.ownerIdentity(),
                FileWorkGate.Mode.DRAINING);
            store.save(1, next);

            assertThat(store.read()).contains(next);
            assertThat(Files.readAttributes(directory.resolve("owner.lock"), BasicFileAttributes.class).fileKey())
                .isEqualTo(lockKey);
            assertThatThrownBy(() -> new FileMaintenanceStateStore(directory, mapper))
                .isInstanceOf(IllegalStateException.class);
        }
        try (var recovered = new FileMaintenanceStateStore(directory, mapper)) {
            assertThat(recovered.read().orElseThrow().epoch()).isEqualTo(2);
            assertThat(Files.readAttributes(directory.resolve("owner.lock"), BasicFileAttributes.class).fileKey())
                .isEqualTo(lockKey);
        }
    }

    @Test
    void replacingTheJournalDirectoryInvalidatesOwnershipInsteadOfLosingTheHistory() throws Exception {
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            Files.move(directory.resolve("journal"), directory.resolve("old-journal"));
            Files.createDirectory(directory.resolve("journal"), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));

            assertThatThrownBy(store::assertOwned).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aSeparateJvmCannotAcquireTheOwnerUntilTheFirstJvmCloses() throws Exception {
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            assertThat(probeOwner()).isEqualTo("LOCK_DENIED");
        }
        assertThat(probeOwner()).isEqualTo("LOCK_OWNED");
    }

    private String probeOwner() throws Exception {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", classpath, OwnerProbe.class.getName(), directory.toString())
            .redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(5, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isZero();
            return new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    @Test
    void externallyRestoringAnOlderStateCannotKeepTheCurrentOwnerOpen() throws Exception {
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            var first = new FileMaintenanceStateStore.State(1, UUID.randomUUID().toString(),
                "isolated-owner", FileWorkGate.Mode.QUIESCENT);
            store.save(0, first);
            byte[] old = Files.readAllBytes(directory.resolve("state.json"));
            store.save(1, new FileMaintenanceStateStore.State(2, first.runId(), first.ownerIdentity(),
                FileWorkGate.Mode.OPEN));
            Files.write(directory.resolve("state.json"), old);

            assertThatThrownBy(store::assertOwned).isInstanceOf(IllegalStateException.class);
        }
    }

    public static class OwnerProbe {
        public static void main(String[] args) {
            try (var store = new FileMaintenanceStateStore(Path.of(args[0]), new ObjectMapper())) {
                System.out.println("LOCK_OWNED");
            } catch (IllegalStateException denied) {
                System.out.println("LOCK_DENIED");
            }
        }
    }
}
