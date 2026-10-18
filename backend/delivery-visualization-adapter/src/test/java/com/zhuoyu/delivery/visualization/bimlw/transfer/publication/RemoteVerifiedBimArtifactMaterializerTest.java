package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactPublicationHandoffPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactStagingPort;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteVerifiedBimArtifactMaterializerTest {

    @TempDir
    Path tempRoot;

    @Test
    void materializesTheExactNineVerifiedMembersUnderFixedPackageNames()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);

        RemoteVerifiedBimArtifactMaterializer.MaterializedPackage result =
            fixture.materializer.materialize(
                fixture.candidate,
                fixture.ownershipProbe,
                handle("bimpubreservation_", 'a')
            );

        try (var children = Files.list(result.packageRoot())) {
            assertThat(children.map(path -> path.getFileName().toString()))
                .containsExactlyInAnyOrder(
                    "model.frag",
                    "properties.json",
                    "relations.json",
                    "component-index.json",
                    "model-metadata.json",
                    "quality-report.json",
                    "thumbnail.png",
                    "preview.png",
                    "manifest.json"
                );
        }
        assertThat(fixture.staging.openedSlots)
            .containsExactlyElementsOf(List.of(
                BimWorkerUploadContracts.UploadSlot.values()
            ));
        assertThat(fixture.ownershipChecks).isGreaterThanOrEqualTo(28);
    }

    @Test
    void isolatesMaterializationDirectoriesByPublicationReservation()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);

        Path first = fixture.materializer.materialize(
            fixture.candidate,
            fixture.ownershipProbe,
            handle("bimpubreservation_", 'a')
        ).packageRoot();
        Path second = fixture.materializer.materialize(
            fixture.candidate,
            fixture.ownershipProbe,
            handle("bimpubreservation_", 'b')
        ).packageRoot();

        assertThat(first).isNotEqualTo(second);
        assertThat(first).exists();
        assertThat(second).exists();
        fixture.materializer.cleanup(first);
        fixture.materializer.cleanup(second);
    }

    @Test
    void rejectsAnOpenedObjectWhoseOpaqueIdentityDiffersFromVerification()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        fixture.staging.mismatchedMetadata = true;

        assertThatThrownBy(() -> fixture.materializer.materialize(
            fixture.candidate,
            fixture.ownershipProbe,
            handle("bimpubreservation_", 'a')
        )).isInstanceOf(BimWorkerPublicationMaterializationException.class)
            .extracting("code")
            .isEqualTo("BIM_WORKER_VERIFIED_MEMBER_METADATA_MISMATCH");
        try (var children = Files.list(tempRoot)) {
            assertThat(children).isEmpty();
        }
    }

    @Test
    void rejectsBytesThatChangeAfterServerSideVerification() throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        fixture.staging.corruptContent = true;

        assertThatThrownBy(() -> fixture.materializer.materialize(
            fixture.candidate,
            fixture.ownershipProbe,
            handle("bimpubreservation_", 'a')
        )).isInstanceOf(BimWorkerPublicationMaterializationException.class)
            .extracting("code")
            .isEqualTo("BIM_WORKER_VERIFIED_MEMBER_DIGEST_MISMATCH");
        try (var children = Files.list(tempRoot)) {
            assertThat(children).isEmpty();
        }
    }

    @Test
    void refusesASymbolicLinkAsTheTrustedMaterializationRoot()
        throws Exception {
        Path real = Files.createDirectory(tempRoot.resolve("real"));
        Path link = tempRoot.resolve("link");
        try {
            Files.createSymbolicLink(link, real);
        } catch (UnsupportedOperationException denied) {
            org.junit.jupiter.api.Assumptions.abort(
                "symbolic links are unavailable"
            );
        }

        assertThatThrownBy(() -> new RemoteVerifiedBimArtifactMaterializer(
            link,
            new FakeStaging()
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesToCleanAnArbitraryNestedDirectory() throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        Path candidate = fixture.materializer.materialize(
            fixture.candidate,
            fixture.ownershipProbe,
            handle("bimpubreservation_", 'a')
        ).packageRoot();
        Path nested = Files.createDirectory(candidate.resolve("nested"));
        Files.writeString(nested.resolve("keep.txt"), "keep");

        assertThatThrownBy(() -> fixture.materializer.cleanup(nested))
            .isInstanceOf(BimWorkerPublicationMaterializationException.class)
            .extracting("code")
            .isEqualTo("BIM_WORKER_PACKAGE_PATH_INVALID");
        assertThat(nested.resolve("keep.txt")).exists();
        fixture.materializer.cleanup(candidate);
    }

    @Test
    void refusesToCleanAnUnownedDirectChild() throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        Path candidate = fixture.materializer.materialize(
            fixture.candidate,
            fixture.ownershipProbe,
            handle("bimpubreservation_", 'a')
        ).packageRoot();
        Path unrelated = Files.createDirectory(
            candidate.getParent().resolve("unrelated")
        );
        Files.writeString(unrelated.resolve("keep.txt"), "keep");

        assertThatThrownBy(() -> fixture.materializer.cleanup(unrelated))
            .isInstanceOf(BimWorkerPublicationMaterializationException.class)
            .extracting("code")
            .isEqualTo("BIM_WORKER_PACKAGE_ROOT_INVALID");
        assertThat(unrelated.resolve("keep.txt")).exists();
        fixture.materializer.cleanup(candidate);
        Files.delete(unrelated.resolve("keep.txt"));
        Files.delete(unrelated);
    }

    private static String handle(String prefix, char fill) {
        return prefix + String.valueOf(fill).repeat(64);
    }

    private static final class Fixture {

        private final FakeStaging staging = new FakeStaging();
        private final RemoteVerifiedBimArtifactMaterializer materializer;
        private final BimWorkerArtifactPublicationHandoffPort.Candidate candidate;
        private int ownershipChecks;
        private final BimLwV2AttemptOwnershipProbe ownershipProbe = () ->
            ownershipChecks++;

        private Fixture(Path root) {
            materializer = new RemoteVerifiedBimArtifactMaterializer(
                root,
                staging
            );
            candidate = PublicationTestFixtures.candidate(staging.members());
        }
    }

    private static final class FakeStaging
        implements BimWorkerArtifactStagingPort {

        private final Map<BimWorkerUploadContracts.UploadSlot, byte[]> contents =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        private final List<BimWorkerUploadContracts.UploadSlot> openedSlots =
            new ArrayList<>();
        private boolean mismatchedMetadata;
        private boolean corruptContent;

        private FakeStaging() {
            for (BimWorkerUploadContracts.UploadSlot slot
                : BimWorkerUploadContracts.UploadSlot.values()) {
                contents.put(
                    slot,
                    ("verified-" + slot.name()).getBytes(StandardCharsets.UTF_8)
                );
            }
        }

        private List<VerifiedMember> members() {
            return contents.entrySet().stream()
                .map(entry -> new VerifiedMember(
                    entry.getKey(),
                    PublicationTestFixtures.handle(
                        "bimuploadobject_",
                        (char) ('1' + entry.getKey().ordinal())
                    ),
                    entry.getValue().length,
                    sha256(entry.getValue()),
                    entry.getKey().mimeType()
                ))
                .toList();
        }

        @Override
        public VerifiedMemberContent openVerified(OpenVerifiedMember command) {
            openedSlots.add(command.member().slot());
            byte[] content = contents.get(command.member().slot());
            byte[] streamed = content.clone();
            if (corruptContent) streamed[0] ^= 1;
            return new VerifiedMemberContent(
                command.batchHandle(),
                command.member().slot(),
                mismatchedMetadata
                    ? PublicationTestFixtures.handle("bimuploadobject_", 'f')
                    : command.member().objectHandle(),
                command.member().sizeBytes(),
                command.member().contentSha256(),
                command.member().mimeType(),
                new ByteArrayInputStream(streamed)
            );
        }

        @Override public void create(CreateBatch command) { }
        @Override public void append(WritePart command, InputStream content) { }
        @Override public void complete(CompleteObject command) { }
        @Override public VerifiedBatch verify(VerifyBatch command) {
            return new VerifiedBatch(
                command.batchHandle(),
                members(),
                Instant.parse("2026-08-08T00:00:00Z")
            );
        }
        @Override public void abort(AbortBatch command) { }

        private static String sha256(byte[] content) {
            try {
                return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content)
                );
            } catch (Exception impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
