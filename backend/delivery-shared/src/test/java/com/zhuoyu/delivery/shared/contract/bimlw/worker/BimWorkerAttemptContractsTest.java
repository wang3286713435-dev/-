package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BimWorkerAttemptContractsTest {

    @Test
    void claimBindsOneNodeLeaseCapabilityAndLogicalSource() {
        BimWorkerAttemptContracts.SourceDescriptor source = validSource();
        BimWorkerAttemptContracts.ClaimedAttempt claim =
            new BimWorkerAttemptContracts.ClaimedAttempt(
                "bimcred_" + "9".repeat(64),
                "bimnode_" + "6".repeat(64),
                "bimjob_" + "7".repeat(64),
                "bimattempt_" + "8".repeat(64),
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
                3L,
                "e".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:20:00Z"),
                source
            );

        assertThat(recordFields(BimWorkerAttemptContracts.ClaimedAttempt.class))
            .containsExactlyInAnyOrder(
                "attemptCredential",
                "nodeId",
                "jobHandle",
                "attemptHandle",
                "capability",
                "leaseEpoch",
                "fencingTokenDigest",
                "leaseIssuedAt",
                "leaseExpiresAt",
                "source"
            )
            .doesNotContain(
                "bucket",
                "objectKey",
                "nasPath",
                "databaseId",
                "minioCredential"
            );
        assertThat(recordFields(BimWorkerAttemptContracts.SourceDescriptor.class))
            .containsExactlyInAnyOrder(
                "sourceHandle",
                "projectHandle",
                "modelHandle",
                "fileHandle",
                "revisionHandle",
                "sourceBindingDigest",
                "format",
                "sizeBytes",
                "contentSha256",
                "contentType"
            )
            .doesNotContain(
                "storageObjectId",
                "physicalObjectVersionId",
                "bucket",
                "objectKey",
                "path"
            );
        assertThat(claim.leaseEpoch()).isEqualTo(3L);
        assertThat(claim.source()).isEqualTo(source);
        assertThat(claim.toString())
            .contains("attemptCredential=<redacted>")
            .doesNotContain("9".repeat(64));
    }

    @Test
    void rejectsANonPositiveLeaseEpoch() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.ClaimedAttempt(
                "bimcred_" + "9".repeat(64),
                "bimnode_" + "6".repeat(64),
                "bimjob_" + "7".repeat(64),
                "bimattempt_" + "8".repeat(64),
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
                0L,
                "e".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:20:00Z"),
                validSource()
            ))
            .withMessageContaining("leaseEpoch")
            .withMessageContaining("positive");
    }

    @Test
    void rejectsAnAttemptTokenThatIsNotOpaque() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.ClaimedAttempt(
                "https://datahub.invalid/attempt/7",
                "bimnode_" + "6".repeat(64),
                "bimjob_" + "7".repeat(64),
                "bimattempt_" + "8".repeat(64),
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
                3L,
                "e".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:20:00Z"),
                validSource()
            ))
            .withMessageContaining("attemptCredential")
            .withMessageContaining("opaque");
    }

    @Test
    void rejectsMalformedExactSourceBindingDigest() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.SourceDescriptor(
                "bimsource_" + "1".repeat(64),
                "bimproject_" + "2".repeat(64),
                "bimmodel_" + "3".repeat(64),
                "bimfile_" + "4".repeat(64),
                "bimrevision_" + "5".repeat(64),
                "not-a-sha256",
                BimWorkerAttemptContracts.SourceFormat.IFC,
                34_639_036L,
                "d".repeat(64),
                "application/x-step"
            ))
            .withMessageContaining("sourceBindingDigest")
            .withMessageContaining("SHA-256");
    }

    @Test
    void rejectsMalformedSourceContentDigest() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.SourceDescriptor(
                "bimsource_" + "1".repeat(64),
                "bimproject_" + "2".repeat(64),
                "bimmodel_" + "3".repeat(64),
                "bimfile_" + "4".repeat(64),
                "bimrevision_" + "5".repeat(64),
                "c".repeat(64),
                BimWorkerAttemptContracts.SourceFormat.IFC,
                34_639_036L,
                "NOT-A-SHA256",
                "application/x-step"
            ))
            .withMessageContaining("contentSha256")
            .withMessageContaining("SHA-256");
    }

    @Test
    void rejectsAnEmptyExactSource() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.SourceDescriptor(
                "bimsource_" + "1".repeat(64),
                "bimproject_" + "2".repeat(64),
                "bimmodel_" + "3".repeat(64),
                "bimfile_" + "4".repeat(64),
                "bimrevision_" + "5".repeat(64),
                "c".repeat(64),
                BimWorkerAttemptContracts.SourceFormat.IFC,
                0L,
                "d".repeat(64),
                "application/x-step"
            ))
            .withMessageContaining("sizeBytes")
            .withMessageContaining("positive");
    }

    @Test
    void rejectsAnEnumerableProjectDatabaseId() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.SourceDescriptor(
                "bimsource_" + "1".repeat(64),
                "project_505",
                "bimmodel_" + "2".repeat(64),
                "bimfile_" + "3".repeat(64),
                "bimrevision_" + "4".repeat(64),
                "c".repeat(64),
                BimWorkerAttemptContracts.SourceFormat.IFC,
                34_639_036L,
                "d".repeat(64),
                "application/x-step"
            ))
            .withMessageContaining("projectHandle")
            .withMessageContaining("opaque");
    }

    @Test
    void rejectsNonOpaqueSourceModelFileAndRevisionHandles() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> sourceWithHandles(
                "C:\\models\\source.rvt",
                "bimmodel_" + "2".repeat(64),
                "bimfile_" + "3".repeat(64),
                "bimrevision_" + "4".repeat(64)
            ))
            .withMessageContaining("sourceHandle");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> sourceWithHandles(
                "bimsource_" + "1".repeat(64),
                "model_18497",
                "bimfile_" + "3".repeat(64),
                "bimrevision_" + "4".repeat(64)
            ))
            .withMessageContaining("modelHandle");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> sourceWithHandles(
                "bimsource_" + "1".repeat(64),
                "bimmodel_" + "2".repeat(64),
                "s3://bucket/model.ifc",
                "bimrevision_" + "4".repeat(64)
            ))
            .withMessageContaining("fileHandle");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> sourceWithHandles(
                "bimsource_" + "1".repeat(64),
                "bimmodel_" + "2".repeat(64),
                "bimfile_" + "3".repeat(64),
                "revision_7"
            ))
            .withMessageContaining("revisionHandle");
    }

    @Test
    void rejectsNonOpaqueNodeJobAndAttemptHandles() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> claimedAttempt(
                "node-1",
                "bimjob_" + "7".repeat(64),
                "bimattempt_" + "8".repeat(64)
            ))
            .withMessageContaining("nodeId");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> claimedAttempt(
                "bimnode_" + "6".repeat(64),
                "job_7",
                "bimattempt_" + "8".repeat(64)
            ))
            .withMessageContaining("jobHandle");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> claimedAttempt(
                "bimnode_" + "6".repeat(64),
                "bimjob_" + "7".repeat(64),
                "attempt_8"
            ))
            .withMessageContaining("attemptHandle");
    }

    @Test
    void rejectsAClaimWhoseCapabilityCannotProcessTheSourceFormat() {
        BimWorkerAttemptContracts.SourceDescriptor rvtSource =
            new BimWorkerAttemptContracts.SourceDescriptor(
                "bimsource_" + "1".repeat(64),
                "bimproject_" + "2".repeat(64),
                "bimmodel_" + "3".repeat(64),
                "bimfile_" + "4".repeat(64),
                "bimrevision_" + "5".repeat(64),
                "c".repeat(64),
                BimWorkerAttemptContracts.SourceFormat.RVT,
                34_639_036L,
                "d".repeat(64),
                "application/vnd.autodesk.revit"
            );

        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.ClaimedAttempt(
                "bimcred_" + "9".repeat(64),
                "bimnode_" + "6".repeat(64),
                "bimjob_" + "7".repeat(64),
                "bimattempt_" + "8".repeat(64),
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
                3L,
                "e".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:20:00Z"),
                rvtSource
            ))
            .withMessageContaining("capability")
            .withMessageContaining("source format");
    }

    @Test
    void rejectsAContentTypeThatDoesNotMatchTheSourceFormat() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerAttemptContracts.SourceDescriptor(
                "bimsource_" + "1".repeat(64),
                "bimproject_" + "2".repeat(64),
                "bimmodel_" + "3".repeat(64),
                "bimfile_" + "4".repeat(64),
                "bimrevision_" + "5".repeat(64),
                "c".repeat(64),
                BimWorkerAttemptContracts.SourceFormat.RVT,
                34_639_036L,
                "d".repeat(64),
                "application/x-step"
            ))
            .withMessageContaining("contentType")
            .withMessageContaining("RVT");
    }

    @Test
    void acceptsExistingCanonicalIfcMimeAliases() {
        for (String contentType : new String[]{
            "application/ifc",
            "application/x-step",
            "model/ifc"
        }) {
            BimWorkerAttemptContracts.SourceDescriptor source =
                new BimWorkerAttemptContracts.SourceDescriptor(
                    "bimsource_" + "1".repeat(64),
                    "bimproject_" + "2".repeat(64),
                    "bimmodel_" + "3".repeat(64),
                    "bimfile_" + "4".repeat(64),
                    "bimrevision_" + "5".repeat(64),
                    "c".repeat(64),
                    BimWorkerAttemptContracts.SourceFormat.IFC,
                    34_639_036L,
                    "d".repeat(64),
                    contentType
                );

            assertThat(source.contentType()).isEqualTo(contentType);
        }
    }

    @Test
    void acceptsAValidLeaseWhoseDurationIsServerPolicyNotWirePolicy() {
        BimWorkerAttemptContracts.ClaimedAttempt claim =
            new BimWorkerAttemptContracts.ClaimedAttempt(
                "bimcred_" + "9".repeat(64),
                "bimnode_" + "6".repeat(64),
                "bimjob_" + "7".repeat(64),
                "bimattempt_" + "8".repeat(64),
                BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
                3L,
                "e".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T18:15:00Z"),
                validSource()
            );

        assertThat(claim.leaseExpiresAt()).isAfter(claim.leaseIssuedAt());
    }

    private static BimWorkerAttemptContracts.SourceDescriptor validSource() {
        return sourceWithHandles(
            "bimsource_" + "1".repeat(64),
            "bimmodel_" + "3".repeat(64),
            "bimfile_" + "4".repeat(64),
            "bimrevision_" + "5".repeat(64)
        );
    }

    private static BimWorkerAttemptContracts.SourceDescriptor sourceWithHandles(
        String sourceHandle,
        String modelHandle,
        String fileHandle,
        String revisionHandle
    ) {
        return new BimWorkerAttemptContracts.SourceDescriptor(
            sourceHandle,
            "bimproject_" + "2".repeat(64),
            modelHandle,
            fileHandle,
            revisionHandle,
            "c".repeat(64),
            BimWorkerAttemptContracts.SourceFormat.IFC,
            34_639_036L,
            "d".repeat(64),
            "application/x-step"
        );
    }

    private static BimWorkerAttemptContracts.ClaimedAttempt claimedAttempt(
        String nodeId,
        String jobHandle,
        String attemptHandle
    ) {
        return new BimWorkerAttemptContracts.ClaimedAttempt(
            "bimcred_" + "9".repeat(64),
            nodeId,
            jobHandle,
            attemptHandle,
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
            3L,
            "e".repeat(64),
            Instant.parse("2026-08-07T16:15:00Z"),
            Instant.parse("2026-08-07T16:20:00Z"),
            validSource()
        );
    }

    private static Set<String> recordFields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());
    }
}
