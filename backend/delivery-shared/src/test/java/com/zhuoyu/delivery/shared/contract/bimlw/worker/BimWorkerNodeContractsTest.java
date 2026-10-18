package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BimWorkerNodeContractsTest {

    @Test
    void capabilityReportCarriesOnlyNodeAndCapacityEvidence() {
        BimWorkerNodeContracts.ResourceCapacity capacity =
            new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L * 1024 * 1024 * 1024,
                48L * 1024 * 1024 * 1024,
                300L * 1024 * 1024 * 1024,
                150L * 1024 * 1024 * 1024,
                1,
                1,
                2,
                2
            );
        BimWorkerNodeContracts.CapabilityReport report =
            new BimWorkerNodeContracts.CapabilityReport(
                "bimnode_" + "1".repeat(64),
                "1.0.0",
                "a".repeat(64),
                "Windows",
                "10.0.26200.8875",
                Set.of(
                    BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
                    BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE
                ),
                List.of(new BimWorkerNodeContracts.ToolIdentity(
                    BimWorkerNodeContracts.ToolKind.REVIT,
                    "20.0.0.377",
                    "b".repeat(64)
                )),
                capacity,
                Instant.parse("2026-08-07T16:13:44Z")
            );

        assertThat(recordFields(BimWorkerNodeContracts.CapabilityReport.class))
            .containsExactlyInAnyOrder(
                "nodeId",
                "agentVersion",
                "agentBuildDigest",
                "operatingSystem",
                "operatingSystemBuild",
                "capabilities",
                "tools",
                "resources",
                "observedAt"
            )
            .doesNotContain(
                "databaseUrl",
                "employeeToken",
                "minioAccessKey",
                "bucket",
                "objectKey",
                "nasPath"
            );
        assertThat(report.nodeId()).startsWith("bimnode_");
        assertThat(report.capabilities()).containsExactlyInAnyOrder(
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
            BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE
        );
        assertThat(report.tools()).extracting(
            BimWorkerNodeContracts.ToolIdentity::tool
        ).containsExactly(BimWorkerNodeContracts.ToolKind.REVIT);
        assertThat(report.resources()).isEqualTo(capacity);
    }

    @Test
    void capabilityEvidenceUsesCanonicalOrderAndUniqueToolKinds() {
        LinkedHashSet<BimWorkerNodeContracts.NodeCapability> reversed =
            new LinkedHashSet<>();
        reversed.add(BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE);
        reversed.add(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE);

        BimWorkerNodeContracts.CapabilityReport report =
            new BimWorkerNodeContracts.CapabilityReport(
                "bimnode_" + "1".repeat(64),
                "1.0.0",
                "a".repeat(64),
                "Windows",
                "10.0.26200.8875",
                reversed,
                List.of(
                    new BimWorkerNodeContracts.ToolIdentity(
                        BimWorkerNodeContracts.ToolKind.IFC_OPEN_SHELL,
                        "0.8.3",
                        "b".repeat(64)
                    )
                ),
                new BimWorkerNodeContracts.ResourceCapacity(
                    16,
                    24,
                    64L,
                    48L,
                    300L,
                    150L,
                    1,
                    1,
                    2,
                    2
                ),
                Instant.parse("2026-08-07T16:13:44Z")
            );

        assertThat(report.capabilities()).containsExactly(
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
            BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE
        );
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerNodeContracts.CapabilityReport(
                "bimnode_" + "1".repeat(64),
                "1.0.0",
                "a".repeat(64),
                "Windows",
                "10.0.26200.8875",
                Set.of(
                    BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE
                ),
                List.of(
                    new BimWorkerNodeContracts.ToolIdentity(
                        BimWorkerNodeContracts.ToolKind.IFC_OPEN_SHELL,
                        "0.8.3",
                        "b".repeat(64)
                    ),
                    new BimWorkerNodeContracts.ToolIdentity(
                        BimWorkerNodeContracts.ToolKind.IFC_OPEN_SHELL,
                        "0.8.4",
                        "c".repeat(64)
                    )
                ),
                new BimWorkerNodeContracts.ResourceCapacity(
                    16,
                    24,
                    64L,
                    48L,
                    300L,
                    150L,
                    0,
                    1,
                    2,
                    2
                ),
                Instant.parse("2026-08-07T16:13:44Z")
            )
        ).withMessageContaining("tool");
    }

    @Test
    void rejectsAStorageLocationMasqueradingAsNodeIdentity() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.CapabilityReport(
                "https://minio.invalid/private/model.ifc",
                "1.0.0",
                "a".repeat(64),
                "Windows",
                "10.0.26200.8875",
                Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
                List.of(),
                new BimWorkerNodeContracts.ResourceCapacity(
                    16,
                    24,
                    64L,
                    48L,
                    300L,
                    150L,
                    1,
                    1,
                    2,
                    2
                ),
                Instant.parse("2026-08-07T16:13:44Z")
            ))
            .withMessageContaining("nodeId")
            .withMessageContaining("opaque");
    }

    @Test
    void rejectsANodeIdentityWithLessThan256BitsOfEntropy() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.CapabilityReport(
                "bimnode_0123456789abcdef",
                "1.0.0",
                "a".repeat(64),
                "Windows",
                "10.0.26200.8875",
                Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
                List.of(),
                new BimWorkerNodeContracts.ResourceCapacity(
                    16,
                    24,
                    64L,
                    48L,
                    300L,
                    150L,
                    1,
                    1,
                    2,
                    2
                ),
                Instant.parse("2026-08-07T16:13:44Z")
            ))
            .withMessageContaining("nodeId")
            .withMessageContaining("opaque");
    }

    @Test
    void rejectsMalformedAgentBuildDigest() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.CapabilityReport(
                "bimnode_" + "1".repeat(64),
                "1.0.0",
                "not-a-sha256",
                "Windows",
                "10.0.26200.8875",
                Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
                List.of(),
                new BimWorkerNodeContracts.ResourceCapacity(
                    16,
                    24,
                    64L,
                    48L,
                    300L,
                    150L,
                    1,
                    1,
                    2,
                    2
                ),
                Instant.parse("2026-08-07T16:13:44Z")
            ))
            .withMessageContaining("agentBuildDigest")
            .withMessageContaining("SHA-256");
    }

    @Test
    void rejectsMalformedToolBuildDigest() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.ToolIdentity(
                BimWorkerNodeContracts.ToolKind.REVIT,
                "20.0.0.377",
                "not-a-sha256"
            ))
            .withMessageContaining("buildDigest")
            .withMessageContaining("SHA-256");
    }

    @Test
    void rejectsImpossibleResourceWatermarks() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L,
                65L,
                300L,
                150L,
                1,
                1,
                2,
                2
            ))
            .withMessageContaining("freeMemoryBytes")
            .withMessageContaining("totalMemoryBytes");
    }

    @Test
    void rejectsImpossibleWorkDiskWatermarks() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L,
                48L,
                300L,
                301L,
                1,
                1,
                2,
                2
            ))
            .withMessageContaining("freeWorkDiskBytes")
            .withMessageContaining("totalWorkDiskBytes");
    }

    @Test
    void rejectsImpossibleCpuTopology() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.ResourceCapacity(
                16,
                8,
                64L,
                48L,
                300L,
                150L,
                1,
                1,
                2,
                2
            ))
            .withMessageContaining("logicalProcessors")
            .withMessageContaining("cpuCores");
    }

    @Test
    void rejectsNegativeOrMissingTransferSlots() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L,
                48L,
                300L,
                150L,
                -1,
                1,
                0,
                2
            ))
            .withMessageContaining("slots")
            .withMessageContaining("non-negative");
    }

    @Test
    void rejectsACapabilityWithoutItsConversionSlot() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.CapabilityReport(
                "bimnode_" + "1".repeat(64),
                "1.0.0",
                "a".repeat(64),
                "Windows",
                "10.0.26200.8875",
                Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
                List.of(),
                new BimWorkerNodeContracts.ResourceCapacity(
                    16,
                    24,
                    64L,
                    48L,
                    300L,
                    150L,
                    1,
                    0,
                    2,
                    2
                ),
                Instant.parse("2026-08-07T16:13:44Z")
            ))
            .withMessageContaining("IFC_OPEN_SOURCE")
            .withMessageContaining("maxIfcSlots");
    }

    @Test
    void rejectsBlankOrControlCharacterBuildLabels() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerNodeContracts.ToolIdentity(
                BimWorkerNodeContracts.ToolKind.REVIT,
                " \t",
                "b".repeat(64)
            ))
            .withMessageContaining("version");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> capabilityReport(
                "1.0.0\r\nforged-log-line",
                "Windows",
                "10.0.26200.8875"
            ))
            .withMessageContaining("agentVersion");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> capabilityReport(
                "1.0.0",
                " ",
                "10.0.26200.8875"
            ))
            .withMessageContaining("operatingSystem");
    }

    @Test
    void acceptsCapacityAboveANonProtocolSchedulerLimit() {
        BimWorkerNodeContracts.ResourceCapacity capacity =
            new BimWorkerNodeContracts.ResourceCapacity(
                64,
                128,
                512L,
                256L,
                10_000L,
                5_000L,
                64,
                64,
                64,
                64
            );

        assertThat(capacity.maxIfcSlots()).isEqualTo(64);
    }

    private static BimWorkerNodeContracts.CapabilityReport capabilityReport(
        String agentVersion,
        String operatingSystem,
        String operatingSystemBuild
    ) {
        return new BimWorkerNodeContracts.CapabilityReport(
            "bimnode_" + "1".repeat(64),
            agentVersion,
            "a".repeat(64),
            operatingSystem,
            operatingSystemBuild,
            Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            List.of(),
            new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L,
                48L,
                300L,
                150L,
                0,
                1,
                2,
                2
            ),
            Instant.parse("2026-08-07T16:13:44Z")
        );
    }

    private static Set<String> recordFields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());
    }
}
