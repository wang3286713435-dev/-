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

    @Test
    void everyAbruptProcessBoundaryHasOneAuthoritativeEpochAndNeverReopens() throws Exception {
        for (var boundary : FileMaintenanceStateStore.CommitBoundary.values()) {
            Path isolated = directory.resolve(boundary.name());
            Files.createDirectory(isolated, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            var initial = new FileMaintenanceStateStore.State(1, UUID.randomUUID().toString(),
                "owner", FileWorkGate.Mode.QUIESCENT);
            try (var store = new FileMaintenanceStateStore(isolated, new ObjectMapper())) { store.save(0, initial); }
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, CrashProbe.class.getName(), isolated.toString(), boundary.name())
                .redirectErrorStream(true).start();
            try {
                assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
                assertThat(process.exitValue()).as(boundary.name()).isEqualTo(71);
            } finally { if (process.isAlive()) process.destroyForcibly(); }
            long committedEpoch = boundary == FileMaintenanceStateStore.CommitBoundary.RECEIPT_TEMPORARY_FORCED ? 1 : 2;
            try (var store = new FileMaintenanceStateStore(isolated, new ObjectMapper())) {
                assertThat(store.read().orElseThrow().epoch()).as(boundary.name()).isEqualTo(committedEpoch);
            }
            try (var runtime = FileMaintenanceRuntime.open(isolated, new ObjectMapper(), "e".repeat(64))) {
                assertThat(runtime.gate().snapshot().rowVersion()).isEqualTo(committedEpoch + 1);
                assertThat(runtime.gate().snapshot().mode()).isEqualTo(committedEpoch == 1
                    ? FileWorkGate.Mode.QUIESCENT : FileWorkGate.Mode.RECOVERY_REQUIRED);
            }
        }
    }

    @Test
    void firstCommitCanBeReadWhenCrashOccursBeforeSnapshotExists() {
        var state = new FileMaintenanceStateStore.State(1, UUID.randomUUID().toString(), "owner", FileWorkGate.Mode.OPEN);
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper(), boundary -> {
            if (boundary == FileMaintenanceStateStore.CommitBoundary.RECEIPT_DIRECTORY_FORCED) throw new IllegalStateException("crash");
        })) { assertThatThrownBy(() -> store.save(0,state)).isInstanceOf(IllegalStateException.class); }
        assertThat(Files.exists(directory.resolve("state.json"))).isFalse();
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            assertThat(store.read()).contains(state);
            store.save(0,state); // ACK unknown: exact repeat is an idempotent observation, not another epoch.
            assertThat(store.read().orElseThrow().epoch()).isEqualTo(1);
        }
    }

    @Test
    void validLegacyHistoryUpgradesButMissingLegacyReceiptRemainsBlocked() throws Exception {
        var state = new FileMaintenanceStateStore.State(1, UUID.randomUUID().toString(), "legacy", FileWorkGate.Mode.QUIESCENT);
        try (var ignored = new FileMaintenanceStateStore(directory, new ObjectMapper())) { }
        writeLegacy(state);
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            assertThat(store.read()).contains(state);
            store.save(1,new FileMaintenanceStateStore.State(2,state.runId(),state.ownerIdentity(),FileWorkGate.Mode.OPEN));
        }
        // Removing an old anchor cannot be hidden by the newer, valid chained receipt.
        try (var entries = Files.list(directory.resolve("journal"))) {
            Files.delete(entries.filter(path -> path.getFileName().toString().startsWith("00000000000000000001-")).findFirst().orElseThrow());
        }
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            assertThatThrownBy(store::read).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void legacyStateAheadOfItsJournalIsNotRepairedByInventingAReceipt() throws Exception {
        try (var ignored = new FileMaintenanceStateStore(directory, new ObjectMapper())) { }
        var first = new FileMaintenanceStateStore.State(1, UUID.randomUUID().toString(), "legacy", FileWorkGate.Mode.QUIESCENT);
        writeLegacy(first);
        Files.write(directory.resolve("state.json"),new ObjectMapper().writeValueAsBytes(
            new FileMaintenanceStateStore.State(2,first.runId(),first.ownerIdentity(),FileWorkGate.Mode.OPEN)));
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            assertThatThrownBy(store::read).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void corruptCommittedReceiptIsNotIgnoredAsAnUnfinishedAttempt() throws Exception {
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            store.save(0,new FileMaintenanceStateStore.State(1,UUID.randomUUID().toString(),"owner",FileWorkGate.Mode.OPEN));
        }
        try (var entries=Files.list(directory.resolve("journal"))) { Files.writeString(entries.findFirst().orElseThrow(),"{"); }
        try (var store = new FileMaintenanceStateStore(directory, new ObjectMapper())) {
            assertThatThrownBy(store::read).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aChecksumValidButUnlinkedReceiptCannotBeAccepted() throws Exception {
        String run=UUID.randomUUID().toString();
        try (var store=new FileMaintenanceStateStore(directory,new ObjectMapper())) {
            store.save(0,new FileMaintenanceStateStore.State(1,run,"owner",FileWorkGate.Mode.QUIESCENT));
            store.save(1,new FileMaintenanceStateStore.State(2,run,"owner",FileWorkGate.Mode.OPEN));
        }
        Path original;
        try (var files=Files.list(directory.resolve("journal"))) {
            original=files.filter(file -> file.getFileName().toString().startsWith("00000000000000000002-")).findFirst().orElseThrow();
        }
        var mapper=new ObjectMapper();
        var tree=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(Files.readAllBytes(original));
        tree.put("previousSha256","f".repeat(64));
        byte[] bytes=mapper.writeValueAsBytes(tree);
        String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        Path replacement=directory.resolve("journal").resolve("00000000000000000002-"+hash+".json");
        Files.write(replacement,bytes);Files.setPosixFilePermissions(replacement,PosixFilePermissions.fromString("rw-------"));
        Files.delete(original);
        try (var store=new FileMaintenanceStateStore(directory,mapper)) {
            assertThatThrownBy(store::read).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void persistenceCostIsOnlyAtTransitionsAndEachCommitHasSixBoundedStages() {
        var stages=new java.util.ArrayList<FileMaintenanceStateStore.CommitBoundary>();
        String run=UUID.randomUUID().toString();
        long started=System.nanoTime();
        try (var store=new FileMaintenanceStateStore(directory,new ObjectMapper(),stages::add)) {
            for(int epoch=1;epoch<=24;epoch++) {
                store.save(epoch-1,new FileMaintenanceStateStore.State(epoch,run,"owner",FileWorkGate.Mode.QUIESCENT));
            }
            assertThat(stages).hasSize(24*6);
        }
        System.out.printf(java.util.Locale.ROOT,"MAINTENANCE_LOCAL_COMMIT_SAMPLE count=24 elapsedMs=%.3f perCommitMs=%.3f%n",
            (System.nanoTime()-started)/1_000_000d,(System.nanoTime()-started)/24_000_000d);
    }

    private void writeLegacy(FileMaintenanceStateStore.State state) throws Exception {
        byte[] bytes=new ObjectMapper().writeValueAsBytes(state);
        String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        Files.write(directory.resolve("state.json"),bytes);
        Files.setPosixFilePermissions(directory.resolve("state.json"),PosixFilePermissions.fromString("rw-------"));
        Path receipt=directory.resolve("journal").resolve(String.format(java.util.Locale.ROOT,"%020d-%s.json",state.epoch(),hash));
        Files.write(receipt,bytes);
        Files.setPosixFilePermissions(receipt,PosixFilePermissions.fromString("rw-------"));
    }

    public static class CrashProbe {
        public static void main(String[] args) {
            var target=FileMaintenanceStateStore.CommitBoundary.valueOf(args[1]);
            try (var store=new FileMaintenanceStateStore(Path.of(args[0]),new ObjectMapper(),boundary -> {
                if(boundary==target)Runtime.getRuntime().halt(71);
            })) {
                var before=store.read().orElseThrow();
                store.save(before.epoch(),new FileMaintenanceStateStore.State(before.epoch()+1,before.runId(),before.ownerIdentity(),FileWorkGate.Mode.OPEN));
            }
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
