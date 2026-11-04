package com.zhuoyu.delivery.datasteward.nas.metadata;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real Java -> native process -> temporary filesystem tests; never uses an admitted business root. */
class PythonProjectMetadataIoPortTest {
    @TempDir Path temporary;

    private Path helper() throws Exception {
        String configured = System.getProperty("metadata.test.helper");
        if (configured != null) return Path.of(configured).toRealPath();
        Path parent = Path.of("").toAbsolutePath();
        for (int i = 0; parent != null && i < 5; i++, parent = parent.getParent()) {
            Path candidate = parent.resolve("scripts/ops/native/nas-project-metadata.py");
            if (Files.isRegularFile(candidate)) return candidate.toRealPath();
        }
        throw new IllegalStateException("Set metadata.test.helper to the pinned native helper");
    }

    private PythonProjectMetadataIoPort port(FileWorkGate gate, String overrideHelperSha) throws Exception {
        Path helper = helper();
        Path python = Path.of(System.getProperty("metadata.test.python", "/usr/bin/python3")).toRealPath();
        return new PythonProjectMetadataIoPort(new ObjectMapper(), helper,
            overrideHelperSha == null ? sha(Files.readAllBytes(helper)) : overrideHelperSha,
            python, sha(Files.readAllBytes(python)), Duration.ofSeconds(5), gate);
    }

    private AdmittedRoot admitted() throws Exception {
        Path authority = temporary.toRealPath();
        Path root = Files.createDirectory(authority.resolve("project")).toRealPath();
        var store = Files.getFileStore(authority);
        String authorityIdentity = identity(store.name() + "\0" + store.type(), authority);
        return new AdmittedRoot("isolated-test", authority, root, authorityIdentity,
            identity(authorityIdentity, root), store.name(), store.type());
    }

    private String identity(String parent, Path path) throws Exception {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return sha(("nas-root-v1\0" + parent + "\0" + attributes.fileKey() + "\0"
            + attributes.creationTime().toInstant()).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha(byte[] bytes) { return ProjectMetadataFileStore.sha256(bytes); }

    @Test void realProcessCreateReadAndExactRetryKeepOneFileAndFrozenVersion() throws Exception {
        var root = admitted();
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var codec = new ProjectMetadataCodec(new ObjectMapper());
        var store = new ProjectMetadataFileStore(codec, port(gate, null));
        var document = ProjectMetadataCodecTest.document();
        var first = store.createOrVerify(root, document, "native-create");
        Path file = root.root().resolve(ProjectMetadataDocument.FILE_NAME);
        byte[] frozen = Files.readAllBytes(file);
        var retry = store.createOrVerify(root, document, "native-retry");
        var read = store.read(root, document.projectId(), "native-read");
        assertEquals(ProjectMetadataFileStore.WriteStatus.CREATED, first.status());
        assertEquals(ProjectMetadataFileStore.WriteStatus.ALREADY_PRESENT, retry.status());
        assertEquals(first.fileIdentity(), retry.fileIdentity());
        assertEquals(first.sha256(), read.sha256());
        assertEquals(document, read.document());
        assertArrayEquals(codec.encode(document), frozen);
        assertArrayEquals(frozen, Files.readAllBytes(file));
        assertEquals(0, gate.snapshot().activeWork());
    }

    @Test void conflictingExistingContentIsPreservedThroughRealProcess() throws Exception {
        var root = admitted();
        Path file = root.root().resolve(ProjectMetadataDocument.FILE_NAME);
        byte[] original = "existing user-owned text".getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var store = new ProjectMetadataFileStore(new ProjectMetadataCodec(new ObjectMapper()), port(gate, null));
        var failure = assertThrows(MetadataFailure.class,
            () -> store.createOrVerify(root, ProjectMetadataCodecTest.document(), "native-conflict"));
        assertEquals(MetadataFailure.Reason.EXISTING_CONTENT_CONFLICT, failure.reason());
        assertFalse(failure.mayHaveWritten());
        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(0, gate.snapshot().activeWork());
    }

    @Test void replacedRootIsRejectedBeforeAnyMetadataWrite() throws Exception {
        var root = admitted();
        Path moved = root.authority().resolve("moved");
        Files.move(root.root(), moved);
        Files.createDirectory(root.root());
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var store = new ProjectMetadataFileStore(new ProjectMetadataCodec(new ObjectMapper()), port(gate, null));
        var failure = assertThrows(MetadataFailure.class,
            () -> store.createOrVerify(root, ProjectMetadataCodecTest.document(), "native-replaced"));
        assertEquals(MetadataFailure.Reason.SOURCE_CHANGED, failure.reason());
        assertFalse(failure.mayHaveWritten());
        assertFalse(Files.exists(root.root().resolve(ProjectMetadataDocument.FILE_NAME)));
        assertFalse(Files.exists(moved.resolve(ProjectMetadataDocument.FILE_NAME)));
    }

    @Test void untrustedHelperAndClosedGateFailBeforeFileCreation() throws Exception {
        var root = admitted();
        var codec = new ProjectMetadataCodec(new ObjectMapper());
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var untrusted = new ProjectMetadataFileStore(codec, port(gate, "0".repeat(64)));
        assertEquals(MetadataFailure.Reason.HELPER_UNTRUSTED, assertThrows(MetadataFailure.class,
            () -> untrusted.createOrVerify(root, ProjectMetadataCodecTest.document(), "native-untrusted")).reason());
        assertEquals(0, gate.snapshot().activeWork());
        gate.drain();
        var closed = new ProjectMetadataFileStore(codec, port(gate, null));
        assertEquals(MetadataFailure.Reason.BUSY, assertThrows(MetadataFailure.class,
            () -> closed.createOrVerify(root, ProjectMetadataCodecTest.document(), "native-quiescent")).reason());
        assertFalse(Files.exists(root.root().resolve(ProjectMetadataDocument.FILE_NAME)));
    }
}
