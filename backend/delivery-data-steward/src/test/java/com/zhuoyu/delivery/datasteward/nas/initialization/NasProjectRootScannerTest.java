package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NasProjectRootScannerTest {
    @TempDir Path temporary;

    @Test
    void observesEveryFirstLevelProjectWithoutDeduplicatingNumericPrefixes() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Files.createDirectory(authority.resolve("95-甲项目"));
        Files.createDirectory(authority.resolve("95-乙项目"));
        Files.writeString(authority.resolve("readme.txt"), "not a project");
        var store = Files.getFileStore(authority);
        var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000);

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
        var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000);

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
        var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000);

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
        var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000);

        assertThatThrownBy(scanner::scan).hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_AMBIGUOUS");
    }

    @Test
    void disabledOrMissingConfigurationDoesNotTouchTheFileSystem() {
        var files = org.mockito.Mockito.mock(NasRootFileSystem.class);
        assertThatThrownBy(() -> new NasProjectRootScanner(files, false, "", "", "", 5000).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_DISABLED");
        assertThatThrownBy(() -> new NasProjectRootScanner(files, true, "", "", "", 5000).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_NOT_CONFIGURED");
        verifyNoInteractions(files);
    }

    @Test
    void aRenameRetainsIdentityButAReplacementDirectoryDoesNot() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path original = Files.createDirectory(authority.resolve("old-name"));
        var store = Files.getFileStore(authority);
        var scanner = new NasProjectRootScanner(new NioNasRootFileSystem(), true, authority.toString(), store.name(), store.type(), 5000);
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
        var snapshot = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000).scan();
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
        var snapshot = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000).scan();
        assertThat(snapshot.roots().getFirst().identityDigest()).isNull();
    }

    @Test
    void aForeignMountInsideTheAuthorityPathIsNotAnAdmissibleNasProject() throws Exception {
        Path authority = Files.createDirectory(temporary.resolve("authority")).toRealPath();
        Path child = Files.createDirectory(authority.resolve("foreign-mount"));
        var store = Files.getFileStore(authority);
        var files = spy(new NioNasRootFileSystem());
        doReturn(new NasRootFileSystem.Store("unapproved-share", store.type())).when(files).store(child);
        var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 5000);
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
        try (var scanner = new NasProjectRootScanner(files, true, authority.toString(), store.name(), store.type(), 50)) {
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
            authority.toString(), "wrong-store", store.type(), 5000).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_UNAVAILABLE")
            .hasMessageNotContaining(authority.toString());
        Path link = Files.createSymbolicLink(temporary.resolve("link"), authority);
        assertThatThrownBy(() -> new NasProjectRootScanner(new NioNasRootFileSystem(), true,
            link.toString(), store.name(), store.type(), 5000).scan()).hasMessageNotContaining(link.toString());
        Files.delete(authority);
        assertThatThrownBy(() -> new NasProjectRootScanner(new NioNasRootFileSystem(), true,
            authority.toString(), store.name(), store.type(), 5000).scan())
            .hasFieldOrPropertyWithValue("code", "NAS_INITIALIZATION_SOURCE_UNAVAILABLE");
    }
}
