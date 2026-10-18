package com.zhuoyu.delivery.visualization.bimlw.transfer.staging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactStagingPort;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileSystemBimWorkerArtifactStagingAdapterTest {

    private static final String HEX_A = "a".repeat(64);
    private static final String HEX_B = "b".repeat(64);
    private static final String HEX_C = "c".repeat(64);
    private static final String BATCH = "bimbatch_" + HEX_A;
    private static final String COMMAND = "bimcmd_" + HEX_B;

    @TempDir
    Path temporaryDirectory;

    @Test
    void survivesAdapterRestartAndReopensOnlyVerifiedContent() throws Exception {
        byte[] content = "verified-fragment-content".getBytes(
            StandardCharsets.UTF_8
        );
        BimWorkerArtifactStagingPort.StagingMember member = member(
            BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL,
            content
        );
        BimWorkerArtifactStagingPort.CreateBatch batch = batch(
            List.of(member)
        );
        FileSystemBimWorkerArtifactStagingAdapter first = adapter();
        first.create(batch);
        first.append(write(member, content), new ByteArrayInputStream(content));
        first.complete(complete(member, content));

        FileSystemBimWorkerArtifactStagingAdapter restarted = adapter();
        BimWorkerArtifactStagingPort.VerifiedBatch verified = restarted.verify(
            verify(batch, List.of(member))
        );
        assertThat(verified.members()).hasSize(1);

        try (BimWorkerArtifactStagingPort.VerifiedMemberContent opened =
            restarted.openVerified(new BimWorkerArtifactStagingPort
                .OpenVerifiedMember(
                    101L,
                    201L,
                    BATCH,
                    COMMAND,
                    batch.inventoryDigest(),
                    verified.members().getFirst()
                ))) {
            assertThat(opened.content().readAllBytes()).isEqualTo(content);
        }
    }

    @Test
    void identicalLostResponseRetryDoesNotDuplicateBytes() throws Exception {
        byte[] content = "same-part".getBytes(StandardCharsets.UTF_8);
        BimWorkerArtifactStagingPort.StagingMember member = member(
            BimWorkerUploadContracts.UploadSlot.PROPERTIES,
            content
        );
        FileSystemBimWorkerArtifactStagingAdapter staging = adapter();
        staging.create(batch(List.of(member)));
        BimWorkerArtifactStagingPort.WritePart write = write(member, content);

        staging.append(write, new ByteArrayInputStream(content));
        staging.append(write, new ByteArrayInputStream(content));
        staging.complete(complete(member, content));

        BimWorkerArtifactStagingPort.VerifiedBatch verified = staging.verify(
            verify(batch(List.of(member)), List.of(member))
        );
        try (BimWorkerArtifactStagingPort.VerifiedMemberContent opened =
            staging.openVerified(new BimWorkerArtifactStagingPort
                .OpenVerifiedMember(
                    101L,
                    201L,
                    BATCH,
                    COMMAND,
                    inventoryDigest(List.of(member)),
                    verified.members().getFirst()
                ))) {
            assertThat(opened.content().readAllBytes()).isEqualTo(content);
        }
    }

    @Test
    void rejectsCorruptOrTrailingPartWithoutChangingStagedBytes() {
        byte[] expected = "expected".getBytes(StandardCharsets.UTF_8);
        byte[] corrupt = "corrupt!".getBytes(StandardCharsets.UTF_8);
        BimWorkerArtifactStagingPort.StagingMember member = member(
            BimWorkerUploadContracts.UploadSlot.RELATIONS,
            expected
        );
        FileSystemBimWorkerArtifactStagingAdapter staging = adapter();
        staging.create(batch(List.of(member)));

        assertThatThrownBy(() -> staging.append(
            write(member, expected),
            new ByteArrayInputStream(corrupt)
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("digest");

        assertThatThrownBy(() -> staging.append(
            write(member, expected),
            new ByteArrayInputStream(
                Arrays.copyOf(expected, expected.length + 1)
            )
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("length");
    }

    @Test
    void rejectsTamperingAfterCompletionAndAbortRemovesOnlyTheBatch()
        throws Exception {
        byte[] content = "component-index".getBytes(StandardCharsets.UTF_8);
        BimWorkerArtifactStagingPort.StagingMember member = member(
            BimWorkerUploadContracts.UploadSlot.COMPONENT_INDEX,
            content
        );
        FileSystemBimWorkerArtifactStagingAdapter staging = adapter();
        BimWorkerArtifactStagingPort.CreateBatch batch = batch(List.of(member));
        staging.create(batch);
        staging.append(write(member, content), new ByteArrayInputStream(content));
        staging.complete(complete(member, content));

        Path payload = Files.walk(temporaryDirectory)
            .filter(path -> path.getFileName().toString().endsWith(".payload"))
            .findFirst()
            .orElseThrow();
        Files.writeString(payload, "tampered", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> staging.verify(verify(batch, List.of(member))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("verified evidence");

        Path sibling = temporaryDirectory.resolve("keep.txt");
        Files.writeString(sibling, "keep", StandardCharsets.UTF_8);
        staging.abort(new BimWorkerArtifactStagingPort.AbortBatch(
            101L,
            BATCH,
            "UPLOAD_REJECTED"
        ));
        assertThat(Files.readString(sibling)).isEqualTo("keep");
        assertThat(Files.walk(temporaryDirectory)
            .noneMatch(path -> path.getFileName().toString()
                .endsWith(".payload"))).isTrue();
    }

    private FileSystemBimWorkerArtifactStagingAdapter adapter() {
        return new FileSystemBimWorkerArtifactStagingAdapter(
            temporaryDirectory,
            1024L * 1024L
        );
    }

    private static BimWorkerArtifactStagingPort.CreateBatch batch(
        List<BimWorkerArtifactStagingPort.StagingMember> selected
    ) {
        List<BimWorkerArtifactStagingPort.StagingMember> all = Arrays.stream(
            BimWorkerUploadContracts.UploadSlot.values()
        ).map(slot -> selected.stream()
            .filter(member -> member.member().slot() == slot)
            .findFirst()
            .orElseGet(() -> member(
                slot,
                ("placeholder-" + slot.name()).getBytes(StandardCharsets.UTF_8)
            )))
            .toList();
        return new BimWorkerArtifactStagingPort.CreateBatch(
            101L,
            201L,
            new BimWorkerProtocolV1.WorkerBinding(
                "bimnode_" + HEX_A,
                "bimattempt_" + HEX_B,
                3L,
                HEX_C
            ),
            BATCH,
            COMMAND,
            HEX_A,
            "bim-lw-artifact-set/2",
            inventoryDigest(all),
            all,
            Instant.parse("2026-08-07T00:00:00Z"),
            Instant.parse("2026-08-07T01:00:00Z")
        );
    }

    private static BimWorkerArtifactStagingPort.VerifyBatch verify(
        BimWorkerArtifactStagingPort.CreateBatch batch,
        List<BimWorkerArtifactStagingPort.StagingMember> selected
    ) {
        return new BimWorkerArtifactStagingPort.VerifyBatch(
            101L,
            201L,
            BATCH,
            COMMAND,
            batch.inventoryDigest(),
            selected
        );
    }

    private static BimWorkerArtifactStagingPort.StagingMember member(
        BimWorkerUploadContracts.UploadSlot slot,
        byte[] content
    ) {
        return new BimWorkerArtifactStagingPort.StagingMember(
            new BimWorkerUploadContracts.UploadMember(
                slot,
                content.length,
                sha256(content),
                slot.mimeType()
            ),
            "bimuploadobject_" + sha256(slot.name())
        );
    }

    private static BimWorkerArtifactStagingPort.WritePart write(
        BimWorkerArtifactStagingPort.StagingMember member,
        byte[] content
    ) {
        return new BimWorkerArtifactStagingPort.WritePart(
            101L,
            BATCH,
            member.member().slot(),
            member.objectHandle(),
            1,
            0L,
            content.length,
            sha256(content),
            true,
            "bimpart_" + sha256("part-" + member.member().slot())
        );
    }

    private static BimWorkerArtifactStagingPort.CompleteObject complete(
        BimWorkerArtifactStagingPort.StagingMember member,
        byte[] content
    ) {
        return new BimWorkerArtifactStagingPort.CompleteObject(
            101L,
            BATCH,
            member.member().slot(),
            member.objectHandle(),
            content.length,
            sha256(content),
            member.member().mimeType()
        );
    }

    private static String inventoryDigest(
        List<BimWorkerArtifactStagingPort.StagingMember> members
    ) {
        return sha256(members.stream()
            .map(member -> member.member().slot().name()
                + ":"
                + member.member().contentSha256())
            .sorted()
            .reduce("", (left, right) -> left + "|" + right));
    }

    private static String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value)
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
