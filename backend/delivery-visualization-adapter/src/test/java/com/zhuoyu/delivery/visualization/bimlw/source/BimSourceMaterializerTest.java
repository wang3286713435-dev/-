package com.zhuoyu.delivery.visualization.bimlw.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceExecutionScope;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimSourceMaterializerTest {

    private static final ExactSourceGrantTestSupport.Pair CAPABILITIES =
        ExactSourceGrantTestSupport.create(java.time.Duration.ofMinutes(30));

    @TempDir
    Path temporaryDirectory;

    @Test
    void materializesOnePinnedSourceThroughBoundedRanges() throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY".getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC");
        BimSourceMaterializer materializer = new BimSourceMaterializer(port, 8);
        Path attempt = temporaryDirectory.resolve("attempt-1");

        try (BimSourceMaterializer.MaterializedSource materialized =
                 materializer.materialize(request(source, "IFC"), attempt)) {
            assertThat(materialized.path()).hasBinaryContent(source);
            assertThat(materialized.source().checksum()).isEqualTo(sha256(source));
            assertThat(materialized.source().sizeBytes()).isEqualTo(source.length);
            assertThat(materialized.source().sourceFormat()).isEqualTo("IFC");
            assertThat(materialized.localSourceIdentity().fileKey())
                .isNotBlank();
            assertThat(materialized.localSourceIdentity().sizeBytes())
                .isEqualTo(source.length);
            assertThat(materialized.localSourceIdentity().checksum())
                .isEqualTo(sha256(source));
            assertThat(materialized.localSourceIdentity().toString())
                .doesNotContain(
                    materialized.localSourceIdentity().fileKey(),
                    sha256(source)
                );
            assertThat(port.ranges).containsExactly(
                new RequestedRange(0, 8),
                new RequestedRange(8, 8),
                new RequestedRange(16, 8),
                new RequestedRange(24, source.length - 24)
            );
            assertThat(port.grants)
                .hasSize(1 + port.ranges.size())
                .allMatch(grant -> grant == port.grants.getFirst());
        }

        assertThat(attempt).doesNotExist();
    }

    @Test
    void createsTheSourceSnapshotWithPrivatePosixPermissions() throws Exception {
        Assumptions.assumeTrue(
            Files.getFileStore(temporaryDirectory)
                .supportsFileAttributeView("posix")
        );
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve("attempt-private");
        String cleanupMarkerNonce = "d".repeat(64);

        try (BimSourceMaterializer.MaterializedSource materialized =
                 materializer.materialize(
                     request(source, "IFC"),
                     attempt,
                     () -> {},
                     cleanupMarkerNonce
                 )) {
            assertThat(Files.getPosixFilePermissions(attempt)).isEqualTo(Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
            ));
            assertThat(Files.getPosixFilePermissions(attempt.resolve("input")))
                .isEqualTo(Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
                ));
            assertThat(Files.getPosixFilePermissions(materialized.path()))
                .isEqualTo(Set.of(
                    PosixFilePermission.OWNER_READ
                ));
            Path cleanupMarker = attempt.resolve(".bim-lw-cleanup");
            assertThat(cleanupMarker).hasContent(cleanupMarkerNonce);
            assertThat(Files.getPosixFilePermissions(cleanupMarker))
                .isEqualTo(Set.of(PosixFilePermission.OWNER_READ));
            Path prelaunch = attempt.resolve(
                ".bim-lw-container-recovery-prelaunch.v1"
            );
            assertThat(prelaunch).hasContent(
                "bim-lw-container-recovery-prelaunch-v1\n"
                    + "cleanup-marker-hash=sha256:"
                    + sha256(cleanupMarkerNonce.getBytes(
                        StandardCharsets.US_ASCII
                    ))
                    + "\n"
            );
            assertThat(Files.getPosixFilePermissions(prelaunch))
                .isEqualTo(Set.of(PosixFilePermission.OWNER_READ));
        }
    }

    @Test
    void rejectsSourceIdentityDriftAndRemovesPrivateAttempt() {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY".getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC") {
            @Override
            public ObjectifiedSource describe(ExactSourceGrant grant) {
                ObjectifiedSource actual = super.describe(grant);
                return new ObjectifiedSource(
                    actual.projectId(),
                    actual.fileId(),
                    actual.revisionId(),
                    actual.sourceRevisionObjectId(),
                    actual.sourceObjectVersionId(),
                    actual.sourceStorageObjectId(),
                    actual.sourcePhysicalObjectVersionId(),
                    "f".repeat(64),
                    actual.sizeBytes(),
                    actual.contentType(),
                    actual.sourceFormat(),
                    actual.lastVerifiedAt()
                );
            }
        };
        BimSourceMaterializer materializer = new BimSourceMaterializer(port, 8);
        Path attempt = temporaryDirectory.resolve("attempt-drift");

        assertThatThrownBy(() -> materializer.materialize(
            request(source, "IFC"), attempt))
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_IDENTITY_MISMATCH")
            );

        assertThat(attempt).doesNotExist();
        assertThat(port.ranges).isEmpty();
    }

    @Test
    void rejectsRangeRevisionDriftAndRemovesPrivateAttempt() {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC") {
            @Override
            public ObjectRange openRange(
                ExactSourceGrant grant,
                long offset,
                long length
            ) {
                ObjectRange actual = super.openRange(grant, offset, length);
                return new ObjectRange(
                    actual.inputStream(),
                    actual.projectId(),
                    actual.fileId(),
                    actual.revisionId() + 1L,
                    actual.sourceRevisionObjectId(),
                    actual.sourceObjectVersionId(),
                    actual.sourceStorageObjectId(),
                    actual.sourcePhysicalObjectVersionId(),
                    actual.totalSizeBytes(),
                    actual.offset(),
                    actual.length(),
                    actual.contentType(),
                    actual.sourceFormat(),
                    actual.checksum()
                );
            }
        };
        BimSourceMaterializer materializer = new BimSourceMaterializer(port, 8);
        Path attempt = temporaryDirectory.resolve("attempt-range-drift");

        assertThatThrownBy(() -> materializer.materialize(
            request(source, "IFC"),
            attempt
        )).isInstanceOfSatisfying(
            BimSourceMaterializationException.class,
            error -> assertThat(error.code())
                .isEqualTo("BIM_SOURCE_RANGE_MISMATCH")
        );

        assertThat(attempt).doesNotExist();
        assertThat(port.ranges).containsExactly(new RequestedRange(0, 8));
    }

    @Test
    void rejectsOversizedSourceBeforeObjectStoreDescribeOrRangeRead() {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC");
        BimSourceMaterializer materializer = new BimSourceMaterializer(port, 8);
        Path attempt = temporaryDirectory.resolve("attempt-oversized");
        ExactSourceGrant oversized = CAPABILITIES.issue(
            grantRequest(new ExactSourceBinding(
                503L,
                18497L,
                9001L,
                9101L,
                11458L,
                12458L,
                "physical-v1",
                sha256(source),
                1024L * 1024L * 1024L + 1L,
                "application/x-step",
                "IFC"
            )));

        assertThatThrownBy(() -> materializer.materialize(oversized, attempt))
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_TOO_LARGE")
            );

        assertThat(port.describeCalls).hasValue(0);
        assertThat(port.ranges).isEmpty();
        assertThat(attempt).doesNotExist();
    }

    @Test
    void rejectsWrongFileHeaderAfterFullChecksumVerification() {
        byte[] source = "NOT-AN-IFC-FILE".getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC");
        BimSourceMaterializer materializer = new BimSourceMaterializer(port, 64);
        Path attempt = temporaryDirectory.resolve("attempt-header");

        assertThatThrownBy(() -> materializer.materialize(
            request(source, "IFC"), attempt))
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code()).isEqualTo("BIM_SOURCE_HEADER_INVALID")
            );

        assertThat(attempt).doesNotExist();
    }

    @Test
    void refusesAnExistingAttemptDirectoryWithoutDeletingItsContents()
        throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC");
        BimSourceMaterializer materializer = new BimSourceMaterializer(port, 8);
        Path attempt = Files.createDirectory(
            temporaryDirectory.resolve("attempt-owned-by-another-run"));
        Path sentinel = Files.writeString(
            attempt.resolve("do-not-delete.txt"),
            "owned by another attempt"
        );

        assertThatThrownBy(() -> materializer.materialize(
            request(source, "IFC"), attempt))
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_ATTEMPT_EXISTS")
            );

        assertThat(sentinel).hasContent("owned by another attempt");
        assertThat(port.ranges).isEmpty();
    }

    @Test
    void stopsBetweenRangesWhenTheAttemptOwnershipGuardIsLost() {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC");
        BimSourceMaterializer materializer = new BimSourceMaterializer(port, 8);
        Path attempt = temporaryDirectory.resolve("attempt-ownership-lost");
        AtomicInteger checkpoints = new AtomicInteger();

        assertThatThrownBy(() -> materializer.materialize(
            request(source, "IFC"),
            attempt,
            () -> {
                if (checkpoints.incrementAndGet() == 4) {
                    throw new BimSourceMaterializationException(
                        "BIM_SOURCE_OWNERSHIP_LOST",
                        "模型转换任务所有权已变化"
                    );
                }
            }
        ))
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_OWNERSHIP_LOST")
            );

        assertThat(port.ranges).containsExactly(new RequestedRange(0, 8));
        assertThat(attempt).doesNotExist();
    }

    @Test
    void reportsASanitizedCleanupFailureWhenClosingAMaterializedSource() {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC");
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            port,
            8,
            root -> {
                throw new IOException("secret cleanup path " + root);
            }
        );
        Path attempt = temporaryDirectory.resolve("attempt-cleanup-failure");
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);

        assertThatThrownBy(materialized::close)
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> {
                    assertThat(error.code()).isEqualTo(
                        "BIM_SOURCE_CLEANUP_FAILED"
                    );
                    assertThat(error.getMessage())
                        .doesNotContain("secret", attempt.toString());
                }
            );
    }

    @Test
    void retainsThePrimaryFailureAndAttachesCleanupFailureAsSuppressed() {
        byte[] source = "NOT-AN-IFC-FILE"
            .getBytes(StandardCharsets.US_ASCII);
        RecordingPort port = new RecordingPort(source, "IFC");
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            port,
            64,
            root -> {
                throw new IOException("secret cleanup path " + root);
            }
        );

        assertThatThrownBy(() -> materializer.materialize(
            request(source, "IFC"),
            temporaryDirectory.resolve("attempt-primary-failure")
        )).isInstanceOfSatisfying(
            BimSourceMaterializationException.class,
            error -> {
                assertThat(error.code()).isEqualTo("BIM_SOURCE_HEADER_INVALID");
                assertThat(error.getSuppressed()).hasSize(1);
                assertThat(error.getSuppressed()[0])
                    .isInstanceOf(BimSourceMaterializationException.class)
                    .hasMessageNotContaining("secret");
            }
        );
    }

    @Test
    void retainsThePrimaryFailureWhenCleanupThrowsARuntimeException() {
        byte[] source = "NOT-AN-IFC-FILE"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            64,
            root -> {
                throw new SecurityException("secret cleanup path " + root);
            }
        );

        assertThatThrownBy(() -> materializer.materialize(
            request(source, "IFC"),
            temporaryDirectory.resolve("attempt-runtime-cleanup-failure")
        )).isInstanceOfSatisfying(
            BimSourceMaterializationException.class,
            error -> {
                assertThat(error.code()).isEqualTo("BIM_SOURCE_HEADER_INVALID");
                assertThat(error.getSuppressed()).hasSize(1);
                assertThat(error.getSuppressed()[0])
                    .isInstanceOf(BimSourceMaterializationException.class)
                    .hasMessageNotContaining("secret");
            }
        );
    }

    @Test
    void allowsCleanupToBeRetriedAfterCloseFails() throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        AtomicInteger cleanupCalls = new AtomicInteger();
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8,
            root -> {
                if (cleanupCalls.incrementAndGet() == 1) {
                    throw new IOException("temporary cleanup failure");
                }
                try (var paths = Files.walk(root)) {
                    for (Path path : paths
                        .sorted(Comparator.reverseOrder())
                        .toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        );
        Path attempt = temporaryDirectory.resolve("attempt-cleanup-retry");
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);

        assertThatThrownBy(materialized::close)
            .isInstanceOf(BimSourceMaterializationException.class);
        assertThat(materialized.path()).exists();

        materialized.close();

        assertThat(cleanupCalls).hasValue(2);
        assertThat(attempt).doesNotExist();
        assertThatThrownBy(materialized::path)
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesToDeleteAnArmedAttemptWhileAContainerDescriptorRemains()
        throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-container-recovery-pending"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        String markerHash = cleanupMarkerHash(attempt);
        writeRecoveryEvidence(
            attempt.resolve(".bim-lw-container-recovery-armed.v1"),
            "bim-lw-container-recovery-armed-v1\n"
                + "cleanup-marker-hash=sha256:" + markerHash + "\n"
        );
        Path descriptor = attempt.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        );
        writeRecoveryEvidence(descriptor, "pending-container-evidence\n");

        assertThatThrownBy(materialized::close)
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_CLEANUP_FAILED")
            );

        assertThat(attempt).exists();
        assertThat(descriptor).exists();
        assertThat(materialized.path()).exists();
    }

    @Test
    void missingPrelaunchWithArmedEvidenceFailsClosed()
        throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-missing-prelaunch-with-armed-evidence"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        Files.delete(attempt.resolve(
            ".bim-lw-container-recovery-prelaunch.v1"
        ));
        writeRecoveryEvidence(
            attempt.resolve(".bim-lw-container-recovery-armed.v1"),
            "bim-lw-container-recovery-armed-v1\n"
        );

        assertThatThrownBy(materialized::close)
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_CLEANUP_FAILED")
            );

        assertThat(attempt).exists();
        assertThat(materialized.path()).exists();
    }

    @Test
    void refusesToDeleteALoneContainerDescriptorWhenArmedEvidenceIsMissing()
        throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-container-recovery-lone-descriptor"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        Path descriptor = attempt.resolve(
            ".bim-lw-container-recovery-ifc-evidence.v1"
        );
        writeRecoveryEvidence(descriptor, "pending-container-evidence\n");

        assertThatThrownBy(materialized::close)
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_CLEANUP_FAILED")
            );

        assertThat(attempt).exists();
        assertThat(descriptor).exists();
        assertThat(materialized.path()).exists();
    }

    @Test
    void refusesToDeleteALoneQuiescentProofWhenArmedEvidenceIsMissing()
        throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-container-recovery-lone-quiescent"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        Path quiescent = attempt.resolve(
            ".bim-lw-container-recovery-quiescent.v1"
        );
        writeRecoveryEvidence(quiescent, "orphaned-quiescent-proof\n");

        assertThatThrownBy(materialized::close)
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_CLEANUP_FAILED")
            );

        assertThat(attempt).exists();
        assertThat(quiescent).exists();
        assertThat(materialized.path()).exists();
    }

    @Test
    void refusesASymbolicLinkArmedContract() throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-container-recovery-armed-symlink"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        Path foreign = temporaryDirectory.resolve("foreign-armed-proof");
        writeRecoveryEvidence(foreign, "foreign-recovery-evidence\n");
        Files.createSymbolicLink(
            attempt.resolve(".bim-lw-container-recovery-armed.v1"),
            foreign
        );

        assertThatThrownBy(materialized::close)
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_CLEANUP_FAILED")
            );

        assertThat(attempt).exists();
        assertThat(materialized.path()).exists();
    }

    @Test
    void refusesAHardLinkedArmedContract() throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-container-recovery-armed-hardlink"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        String markerHash = cleanupMarkerHash(attempt);
        Path foreign = temporaryDirectory.resolve("hard-linked-armed-proof");
        writeRecoveryEvidence(
            foreign,
            "bim-lw-container-recovery-armed-v1\n"
                + "cleanup-marker-hash=sha256:" + markerHash + "\n"
        );
        Files.createLink(
            attempt.resolve(".bim-lw-container-recovery-armed.v1"),
            foreign
        );

        assertThatThrownBy(materialized::close)
            .isInstanceOfSatisfying(
                BimSourceMaterializationException.class,
                error -> assertThat(error.code())
                    .isEqualTo("BIM_SOURCE_CLEANUP_FAILED")
            );

        assertThat(attempt).exists();
        assertThat(materialized.path()).exists();
    }

    @Test
    void deletesAnArmedAttemptOnlyWithExactMarkerBoundQuiescentEvidence()
        throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-container-recovery-quiescent"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        String markerHash = cleanupMarkerHash(attempt);
        writeRecoveryEvidence(
            attempt.resolve(".bim-lw-container-recovery-armed.v1"),
            "bim-lw-container-recovery-armed-v1\n"
                + "cleanup-marker-hash=sha256:" + markerHash + "\n"
        );
        writeRecoveryEvidence(
            attempt.resolve(".bim-lw-container-recovery-quiescent.v1"),
            "bim-lw-container-recovery-quiescent-v1\n"
                + "cleanup-marker-hash=sha256:" + markerHash + "\n"
        );

        materialized.close();

        assertThat(attempt).doesNotExist();
    }

    @Test
    void refusesAStaleQuiescentProofFromAnotherAttempt() throws Exception {
        byte[] source = "ISO-10303-21;\nREAL IFC BODY"
            .getBytes(StandardCharsets.US_ASCII);
        BimSourceMaterializer materializer = new BimSourceMaterializer(
            new RecordingPort(source, "IFC"),
            8
        );
        Path attempt = temporaryDirectory.resolve(
            "attempt-container-recovery-stale"
        );
        BimSourceMaterializer.MaterializedSource materialized =
            materializer.materialize(request(source, "IFC"), attempt);
        String markerHash = cleanupMarkerHash(attempt);
        writeRecoveryEvidence(
            attempt.resolve(".bim-lw-container-recovery-armed.v1"),
            "bim-lw-container-recovery-armed-v1\n"
                + "cleanup-marker-hash=sha256:" + markerHash + "\n"
        );
        writeRecoveryEvidence(
            attempt.resolve(".bim-lw-container-recovery-quiescent.v1"),
            "bim-lw-container-recovery-quiescent-v1\n"
                + "cleanup-marker-hash=sha256:" + "0".repeat(64) + "\n"
        );

        assertThatThrownBy(materialized::close)
            .isInstanceOf(BimSourceMaterializationException.class);

        assertThat(attempt).exists();
        assertThat(materialized.path()).exists();
    }

    private static String cleanupMarkerHash(Path attempt) throws Exception {
        byte[] marker = Files.readAllBytes(attempt.resolve(".bim-lw-cleanup"));
        return sha256(marker);
    }

    private static void writeRecoveryEvidence(Path path, String content)
        throws Exception {
        Files.writeString(path, content, StandardCharsets.US_ASCII);
        Files.setPosixFilePermissions(
            path,
            Set.of(PosixFilePermission.OWNER_READ)
        );
    }

    private static ExactSourceGrant request(
        byte[] source,
        String format
    ) {
        return CAPABILITIES.issue(
            grantRequest(new ExactSourceBinding(
                503L,
                18497L,
                9001L,
                9101L,
                11458L,
                12458L,
                "physical-v1",
                sha256(source),
                source.length,
                "IFC".equals(format)
                    ? "application/x-step"
                    : "application/x-rvt",
                format
            ))
        );
    }

    private static ExactSourceGrantRequest grantRequest(
        ExactSourceBinding binding
    ) {
        return new ExactSourceGrantRequest(
            binding,
            new ExactSourceExecutionScope(
                7001L,
                6001L,
                3L,
                "b".repeat(64),
                "bim-lw-v2-source-materialization"
            )
        );
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record RequestedRange(long offset, long length) {
    }

    private static class RecordingPort implements ObjectificationReadPort {

        private final byte[] content;
        private final String format;
        private final List<RequestedRange> ranges = new ArrayList<>();
        private final List<ExactSourceGrant> grants = new ArrayList<>();
        private final AtomicInteger describeCalls = new AtomicInteger();

        private RecordingPort(byte[] content, String format) {
            this.content = content;
            this.format = format;
        }

        @Override
        public ObjectifiedSource describe(ExactSourceGrant grant) {
            describeCalls.incrementAndGet();
            grants.add(grant);
            return new ObjectifiedSource(
                grant.projectId(),
                grant.fileId(),
                grant.revisionId(),
                grant.sourceRevisionObjectId(),
                grant.sourceObjectVersionId(),
                grant.storageObjectId(),
                grant.physicalObjectVersionId(),
                sha256(content),
                content.length,
                grant.mimeType(),
                format,
                null
            );
        }

        @Override
        public ObjectRange openRange(
            ExactSourceGrant grant,
            long offset,
            long length
        ) {
            ranges.add(new RequestedRange(offset, length));
            grants.add(grant);
            int start = Math.toIntExact(offset);
            int end = Math.toIntExact(offset + length);
            return new ObjectRange(
                new ByteArrayInputStream(java.util.Arrays.copyOfRange(content, start, end)),
                grant.projectId(),
                grant.fileId(),
                grant.revisionId(),
                grant.sourceRevisionObjectId(),
                grant.sourceObjectVersionId(),
                grant.storageObjectId(),
                grant.physicalObjectVersionId(),
                content.length,
                offset,
                length,
                grant.mimeType(),
                grant.sourceFormat(),
                sha256(content)
            );
        }
    }
}
