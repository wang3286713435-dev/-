package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.awaitility.Awaitility.await;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NasProjectRootScannerTest {
    @TempDir Path temporary;
    private final FileWorkGate gate = new FileWorkGate(FileWorkGate.Mode.OPEN);

    @Test void closedModesRejectBothScannerEntrypointsBeforeFilesystemAccess() {
        for (var mode : java.util.List.of(FileWorkGate.Mode.QUIESCENT, FileWorkGate.Mode.DRAINING, FileWorkGate.Mode.RECOVERY_REQUIRED)) {
            var closed = new FileWorkGate(mode);
            var files = org.mockito.Mockito.mock(NasRootFileSystem.class);
            try (var scanner = new NasProjectRootScanner(files, true, "/unread/authority", "fixture", "local", 100, closed)) {
                assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
                assertThatThrownBy(() -> scanner.admitWorkerRoot(Path.of("/unread/authority/project"), "unused", "unused"))
                    .hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
                verifyNoInteractions(files);
                assertThat(closed.snapshot().activeWork()).isZero();
            }
        }
    }

    @Test void admittedParentCanProbeWhileDraining() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Files.createDirectory(authority.resolve("project"));
        var store = Files.getFileStore(authority);
        try (var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000, gate)) {
            try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN)) {
                gate.drain();
                var observed = scanner.scan().roots().getFirst();
                assertThat(scanner.admitWorkerRoot(authority.resolve("project"), observed.identityDigest(), "isolated").root())
                    .isEqualTo(authority.resolve("project"));
                assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            }
            await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(gate.snapshot().activeWork()).isZero());
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        }
    }

    @Test void rejectedScheduleClosesOnlyItsReservedChild() {
        var files = org.mockito.Mockito.mock(NasRootFileSystem.class);
        var scanner = new NasProjectRootScanner(files, true, "/unread/authority", "fixture", "local", 100, gate);
        scanner.close();
        assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_BUSY");
        assertThat(gate.snapshot().activeWork()).isZero();
        verifyNoInteractions(files);
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test
    @org.junit.jupiter.api.Timeout(10)
    void timedOutWorkerProbeAndShutdownRetainChildUntilUninterruptibleStatActuallyExits() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path project = Files.createDirectory(authority.resolve("project"));
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown(); gate.drain();
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) { /* Real callback remains blocked. */ }
            }
            return invocation.callRealMethod();
        }).when(files).stat(authority);
        try (var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 100, gate)) {
            try {
                try (var parent = gate.open(FileWorkGate.Kind.NAS_SCAN);
                     var source = gate.open(FileWorkGate.Kind.SOURCE_IO)) {
                    assertThatThrownBy(() -> scanner.admitWorkerRoot(project, "unobserved", "isolated-test"))
                        .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_TIMEOUT");
                }
                assertThat(entered.await(1, TimeUnit.SECONDS)).isTrue();
                scanner.close();
                assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
                assertThat(gate.snapshot().activeWork()).isEqualTo(1);
            } finally {
                release.countDown();
                await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
                    assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
                    assertThat(gate.snapshot().activeWork()).isZero();
                });
            }
        }
    }

    @Test
    void observesEveryFirstLevelProjectWithoutDeduplicatingNumericPrefixes() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Files.createDirectory(authority.resolve("95-甲项目"));
        Files.createDirectory(authority.resolve("95-乙项目"));
        Files.writeString(authority.resolve("readme.txt"), "not a project");
        var store = Files.getFileStore(authority);
        var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000, gate);

        var snapshot = scanner.scan();

        assertThat(snapshot.roots()).extracting(NasProjectRootScanner.ObservedRoot::name)
            .containsExactly("95-乙项目", "95-甲项目");
        assertThat(snapshot.roots()).extracting(NasProjectRootScanner.ObservedRoot::identityDigest)
            .doesNotHaveDuplicates().allMatch(value -> value.matches("[a-f0-9]{64}"));
        assertThat(snapshot.excludedEntries()).isEqualTo(1);
        assertThat(snapshot.toString()).doesNotContain(authority.toString());
    }

    @Test
    void refusesAnIncompleteObservationWhenProjectRootsChangeDuringDiscovery() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Files.createDirectory(authority.resolve("existing"));
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(invocation -> {
            var entries = invocation.callRealMethod();
            if (calls.incrementAndGet() == 1) Files.createDirectory(authority.resolve("arrived-during-list"));
            return entries;
        }).when(files).children(authority);
        var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000, gate);

        assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_CHANGED");
    }

    @Test
    void excludesOnlyExplicitSystemDirectoriesAndNeverFollowsLinks() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Files.createDirectory(authority.resolve("#recycle"));
        Files.createDirectory(authority.resolve(".snapshot"));
        Files.createDirectory(authority.resolve("@eaDir"));
        Files.createDirectory(authority.resolve(".delivery-quarantine"));
        Files.createDirectory(authority.resolve("无编号项目"));
        Files.createDirectory(authority.resolve(".hidden-project"));
        Files.createSymbolicLink(authority.resolve("linked-project"), temporary);
        var store = Files.getFileStore(authority);
        var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000, gate);

        var snapshot = scanner.scan();

        assertThat(snapshot.roots()).extracting(NasProjectRootScanner.ObservedRoot::name)
            .containsExactly(".hidden-project", "无编号项目");
        assertThat(snapshot.excludedEntries()).isEqualTo(5);
    }

    @Test
    void refusesAmbiguousDirectoryIdentityInsteadOfBindingTwoProjectsToOneSource() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path first = Files.createDirectory(authority.resolve("first"));
        Path second = Files.createDirectory(authority.resolve("second"));
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        doReturn(files.stat(first)).when(files).stat(second);
        var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000, gate);

        assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_AMBIGUOUS");
    }

    @Test
    void disabledOrMissingConfigurationDoesNotTouchTheFileSystem() {
        var files = org.mockito.Mockito.mock(NasRootFileSystem.class);
        assertThatThrownBy(() -> new NasProjectRootScanner(files, false, "", "", "", 5000, gate).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_DISABLED");
        assertThatThrownBy(() -> new NasProjectRootScanner(files, true, "", "", "", 5000, gate).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_NOT_CONFIGURED");
        verifyNoInteractions(files);
    }

    @Test
    void aRenameRetainsIdentityButAReplacementDirectoryDoesNot() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path original = Files.createDirectory(authority.resolve("old-name"));
        var store = Files.getFileStore(authority);
        var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000, gate);
        String before = scanner.scan().roots().getFirst().identityDigest();
        Files.move(original, authority.resolve("new-name"));
        assertThat(scanner.scan().roots().getFirst().identityDigest()).isEqualTo(before);
        Files.createDirectory(original);
        assertThat(scanner.scan().roots()).extracting(NasProjectRootScanner.ObservedRoot::identityDigest).doesNotHaveDuplicates();
    }

    @Test
    void missingDirectoryIdentityIsExplicitAndNeverSynthesizedFromName() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path child = Files.createDirectory(authority.resolve("project"));
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        doReturn(new NasRootFileSystem.Metadata(true, false, null, java.time.Instant.EPOCH)).when(files).stat(child);
        var snapshot = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000, gate).scan();
        assertThat(snapshot.roots()).hasSize(1);
        assertThat(snapshot.roots().getFirst().identityDigest()).isNull();
    }

    @Test
    void aRecycledFileKeyWithoutCreationEvidenceCannotProveDirectoryIdentity() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path child = Files.createDirectory(authority.resolve("project"));
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        doReturn(new NasRootFileSystem.Metadata(true, false, "reusable-inode", java.time.Instant.EPOCH)).when(files).stat(child);
        var snapshot = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000, gate).scan();
        assertThat(snapshot.roots().getFirst().identityDigest()).isNull();
    }

    @Test
    void aForeignMountInsideTheAuthorityPathIsNotAnAdmissibleNasProject() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path child = Files.createDirectory(authority.resolve("foreign-mount"));
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        doReturn(new NasRootFileSystem.Store("unapproved-share", store.type())).when(files).store(child);
        var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000, gate);
        assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_UNAVAILABLE");
    }

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void anUninterruptibleNasProbeTimesOutAndCannotCreateUnlimitedBackgroundReads() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        var release = new java.util.concurrent.CountDownLatch(1);
        var entered = new java.util.concurrent.CountDownLatch(2);
        doAnswer(invocation -> {
            entered.countDown();
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) { /* Simulate blocked SMB I/O. */ }
            }
            return invocation.callRealMethod();
        }).when(files).children(authority);
        try (var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 50, gate)) {
            try {
                assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_TIMEOUT");
                assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_TIMEOUT");
                assertThat(entered.await(1, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_BUSY");
            } finally { release.countDown(); }
        }
    }

    @Test
    void refusesOfflineWrongVolumeAndSymlinkAuthorityWithoutExposingPaths() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        var store = Files.getFileStore(authority);
        assertThatThrownBy(() -> new NasProjectRootScanner(new NioNasRootFileSystem(), true,
            authority.toString(), "wrong-store", store.type(), 5000, gate).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_UNAVAILABLE")
            .hasMessageNotContaining(authority.toString());
        Path link = Files.createSymbolicLink(temporary.resolve("link"), authority);
        assertThatThrownBy(() -> new NasProjectRootScanner(new NioNasRootFileSystem(), true,
            link.toString(), store.name(), store.type(), 5000, gate).scan()).hasMessageNotContaining(link.toString());
        Files.delete(authority);
        assertThatThrownBy(() -> new NasProjectRootScanner(new NioNasRootFileSystem(), true,
            authority.toString(), store.name(), store.type(), 5000, gate).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_UNAVAILABLE");
    }
}
