package com.zhuoyu.delivery.visualization.bimlw.application.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator.Bounds;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator.ComponentIdentity;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator.FragmentsProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator.FragmentsProbeResult;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator.FragmentsSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator.PayloadContent;
import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionSeed;
import java.awt.image.BufferedImage;
import java.util.AbstractSet;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BimArtifactSemanticValidatorTest {

    @TempDir
    Path tempDirectory;

    private static final Bounds BOUNDS = new Bounds(
        new BimArtifactSemanticValidator.Vector3(0, 0, 0),
        new BimArtifactSemanticValidator.Vector3(10, 20, 30)
    );
    private static final Set<ComponentIdentity> COMPONENTS = Set.of(
        new ComponentIdentity(16, "ifc-guid-wall", "IfcWall"),
        new ComponentIdentity(17, "ifc-guid-slab", "IfcSlab")
    );

    @Test
    void keepsTheDefaultBudgetLargeEnoughForDenseEnterpriseIfcProperties() {
        assertThat(BimArtifactSemanticValidator.MAX_PROPERTIES_JSON_TOKENS)
            .isGreaterThanOrEqualTo(12_000_000L);
        assertThat(
            BimArtifactSemanticValidator.MAX_PROPERTIES_JSON_TEXT_CHARACTERS
        ).isGreaterThanOrEqualTo(64L * 1024 * 1024);
        assertThat(BimArtifactSemanticValidator.MAX_TOTAL_JSON_TOKENS)
            .isGreaterThanOrEqualTo(17_000_000L);
        assertThat(
            BimArtifactSemanticValidator.MAX_TOTAL_JSON_TEXT_CHARACTERS
        ).isGreaterThanOrEqualTo(96L * 1024 * 1024);
    }

    @Test
    void validatesOneCompleteSemanticallyConsistentArtifactSet() throws Exception {
        Fixture fixture = validFixture();
        BimArtifactSemanticValidator validator = new BimArtifactSemanticValidator();

        BimArtifactSemanticValidator.ValidationResult result = validator.validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                new ByteArrayInputStream(fixture.bytes().get(payload.slot())),
                payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        );

        assertThat(result.componentCount()).isEqualTo(2);
        assertThat(result.triangleCount()).isEqualTo(24);
        assertThat(result.bounds()).isEqualTo(BOUNDS);
        assertThat(result.payloads()).hasSize(8);
        assertThat(result.artifactSetDigest())
            .isEqualTo(fixture.manifest().artifactSetDigest());
    }

    @Test
    void derivesADigestBoundProjectionSeedDuringTheValidationPass()
        throws Exception {
        Fixture fixture = validFixture();

        ComponentProjectionSeed seed = validate(fixture).projectionSeed();

        assertThat(seed.artifactSetDigest())
            .isEqualTo(fixture.manifest().artifactSetDigest());
        assertThat(seed.payloadDigests()).isEqualTo(
            new ComponentProjectionSeed.PayloadDigests(
                payload(fixture, BimArtifactPayloadSlot.COMPONENT_INDEX).checksum(),
                payload(fixture, BimArtifactPayloadSlot.PROPERTIES).checksum(),
                payload(fixture, BimArtifactPayloadSlot.RELATIONS).checksum()
            )
        );
        assertThat(seed.components()).containsExactly(
            new ComponentProjectionSeed.Component(
                16L,
                "ifc-guid-wall",
                "Wall",
                "IfcWall",
                null,
                null
            ),
            new ComponentProjectionSeed.Component(
                17L,
                "ifc-guid-slab",
                "Slab",
                "IfcSlab",
                null,
                null
            )
        );
    }

    @Test
    void derivesNamesTypesAndNearestStoreyWithoutReparsingArtifacts()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PROPERTIES,
            json("""
                {
                  "schemaVersion":"bim-lw-properties/1",
                  "records":[
                    {"localId":16,"sourceStableId":"ifc-guid-wall","attributes":{"Name":"Property Wall","ObjectType":"Partition","PredefinedType":"IGNORED"},"propertySets":[]},
                    {"localId":17,"sourceStableId":"ifc-guid-slab","attributes":{"PredefinedType":"FLOOR"},"propertySets":[]}
                  ]
                }
                """)
        );
        fixture = withPayload(
            fixture,
            BimArtifactPayloadSlot.RELATIONS,
            json("""
                {
                  "schemaVersion":"bim-lw-relations/1",
                  "spatialTree":[{
                    "localId":1,"sourceStableId":"project-guid","ifcClass":"IfcProject","name":"Project",
                    "children":[{
                      "localId":2,"sourceStableId":"storey-guid","ifcClass":"IfcBuildingStorey","name":"Level 02",
                      "children":[
                        {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall","name":"Spatial Wall","children":[]},
                        {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab","name":"Spatial Slab","children":[]}
                      ]
                    }]
                  }],
                  "relations":[{"type":"CONTAINS","fromLocalId":16,"toLocalIds":[17]}]
                }
                """)
        );
        fixture = withPayload(
            fixture,
            BimArtifactPayloadSlot.QUALITY_REPORT,
            validQualityReport(1, 1, validCoverage(), 4, 3)
        );

        assertThat(validate(fixture).projectionSeed().components())
            .containsExactly(
                new ComponentProjectionSeed.Component(
                    16L,
                    "ifc-guid-wall",
                    "Property Wall",
                    "IfcWall",
                    "Partition",
                    "Level 02"
                ),
                new ComponentProjectionSeed.Component(
                    17L,
                    "ifc-guid-slab",
                    "Spatial Slab",
                    "IfcSlab",
                    "FLOOR",
                    "Level 02"
                )
            );
    }

    @Test
    void projectionSeedDoesNotReopenAnyValidatedPayload() throws Exception {
        Fixture fixture = validFixture();
        EnumMap<BimArtifactPayloadSlot, AtomicInteger> opens = new EnumMap<>(
            BimArtifactPayloadSlot.class
        );
        BimArtifactPayloadSlot.requiredSlots().forEach(slot ->
            opens.put(slot, new AtomicInteger())
        );

        new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> {
                opens.get(payload.slot()).incrementAndGet();
                return new PayloadContent(
                    new ByteArrayInputStream(fixture.bytes().get(payload.slot())),
                    payload.mimeType()
                );
            },
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        );

        assertThat(opens.values())
            .allSatisfy(count -> assertThat(count).hasValue(1));
    }

    @Test
    void blankOptionalProjectionAttributesUseTheDocumentedFallbacks()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PROPERTIES,
            json("""
                {
                  "schemaVersion":"bim-lw-properties/1",
                  "records":[
                    {"localId":16,"sourceStableId":"ifc-guid-wall","attributes":{"Name":"  ","ObjectType":" ","PredefinedType":"STANDARD"},"propertySets":[]},
                    {"localId":17,"sourceStableId":"ifc-guid-slab","attributes":{},"propertySets":[]}
                  ]
                }
                """)
        );

        assertThat(validate(fixture).projectionSeed().components().get(0))
            .extracting(
                ComponentProjectionSeed.Component::name,
                ComponentProjectionSeed.Component::type
            )
            .containsExactly("Wall", "STANDARD");
    }

    @Test
    void rejectsZeroLocalIdWithThePayloadSpecificValidationCode()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.COMPONENT_INDEX,
            json("""
                {
                  "schemaVersion":"bim-lw-component-index/1",
                  "sourceSystem":"IFC_GLOBAL_ID",
                  "components":[
                    {"localId":0,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall"},
                    {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab"}
                  ]
                }
                """)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_COMPONENT_INDEX_INVALID")
            );
    }

    @Test
    void rejectsAConsistentPackageBoundToTheWrongImmutableRevision()
        throws Exception {
        Fixture fixture = validFixture();
        BimArtifactSemanticValidator.ExpectedTarget wrongTarget =
            new BimArtifactSemanticValidator.ExpectedTarget(
                new BimArtifactManifestV2.Binding(
                    "project-1",
                    "model-1",
                    "asset-1",
                    "file-1",
                    "revision-2"
                ),
                fixture.manifest().source(),
                fixture.manifest().converter(),
                fixture.manifest().configHash()
            );

        assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            wrongTarget,
            payload -> new PayloadContent(
                new ByteArrayInputStream(fixture.bytes().get(payload.slot())),
                payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        ))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_EXPECTED_TARGET_MISMATCH")
            );
    }

    @Test
    void rejectsAnAggregateDigestThatDoesNotMatchTheFrozenV2Policy()
        throws Exception {
        Fixture fixture = validFixture();
        BimArtifactManifestV2 valid = fixture.manifest();
        BimArtifactManifestV2 tampered = new BimArtifactManifestV2(
            valid.manifestSchemaVersion(),
            valid.binding(),
            valid.source(),
            valid.converter(),
            valid.configHash(),
            valid.payloads(),
            valid.payloadSetDigest(),
            valid.bindingManifestDigest(),
            "f".repeat(64)
        );
        Fixture tamperedFixture = new Fixture(tampered, fixture.bytes());

        assertThatThrownBy(() -> validate(tamperedFixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_AGGREGATE_DIGEST_INVALID")
            );
    }

    @Test
    void rejectsAHighDensityJsonPayloadBeforeReadingTheWholeDocument()
        throws Exception {
        String denseValues = "0,".repeat(500_000) + "0";
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.COMPONENT_INDEX,
            json("""
                {
                  "schemaVersion":"bim-lw-component-index/1",
                  "sourceSystem":"IFC_GLOBAL_ID",
                  "components":[
                    {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall"},
                    {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab"}
                  ],
                  "denseValues":[%s]
                }
                """.formatted(denseValues))
        );
        AtomicInteger componentBytesRead = new AtomicInteger();
        BimArtifactSemanticValidator validator = new BimArtifactSemanticValidator(
            manifest -> true,
            new BimArtifactSemanticValidator.JsonResourceLimits(
                256,
                10_000_000,
                10,
                10,
                10,
                10,
                10
            )
        );

        assertThatThrownBy(() -> validator.validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                payload.slot() == BimArtifactPayloadSlot.COMPONENT_INDEX
                    ? countingInput(
                        fixture.bytes().get(payload.slot()),
                        componentBytesRead
                    )
                    : new ByteArrayInputStream(
                        fixture.bytes().get(payload.slot())
                    ),
                payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        ))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED")
            );
        assertThat(componentBytesRead.get())
            .isLessThan(fixture.bytes()
                .get(BimArtifactPayloadSlot.COMPONENT_INDEX)
                .length / 2);
    }

    @Test
    void mapsJacksonStreamConstraintFailuresToTheJsonResourceLimit()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PROPERTIES,
            propertiesWithNote("x".repeat(2 * 1024 * 1024 + 1))
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED")
            );
    }

    @Test
    void keepsOrdinaryMalformedJsonDistinctFromResourceExhaustion()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.COMPONENT_INDEX,
            json("{\"schemaVersion\":")
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_JSON_INVALID")
            );
    }

    @Test
    void rejectsTheHundredThousandAndFirstStreamedComponentWithoutOom()
        throws Exception {
        Fixture fixture = validFixture();
        Path componentIndex = Files.createTempFile(
            "bim-lw-component-index-limit-",
            ".json"
        );
        try {
            writeComponentIndex(componentIndex, 100_001);
            BimArtifactManifestV2 manifest = manifestReplacingPayload(
                fixture.manifest(),
                BimArtifactPayloadSlot.COMPONENT_INDEX,
                sha256(componentIndex),
                Files.size(componentIndex)
            );

            assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
                manifest,
                expectedTarget(manifest),
                payload -> new PayloadContent(
                    payload.slot() == BimArtifactPayloadSlot.COMPONENT_INDEX
                        ? Files.newInputStream(componentIndex)
                        : new ByteArrayInputStream(
                            fixture.bytes().get(payload.slot())
                        ),
                    payload.mimeType()
                ),
                snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
            ))
                .isInstanceOfSatisfying(
                    BimArtifactValidationException.class,
                    error -> assertThat(error.failureCode())
                        .isEqualTo("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED")
                );
        } finally {
            Files.deleteIfExists(componentIndex);
        }
    }

    @Test
    void validatesTheCompleteHundredThousandComponentContractWithin128m()
        throws Exception {
        int componentCount = 100_000;
        FileFixture fixture = writeLargeValidFixture(
            tempDirectory,
            componentCount,
            LargeRelationShape.ONE_RELATION_PER_COMPONENT,
            0
        );
        AtomicBoolean fragmentsProbed = new AtomicBoolean();

        BimArtifactSemanticValidator.ValidationResult result =
            new BimArtifactSemanticValidator().validate(
                fixture.manifest(),
                expectedTarget(fixture.manifest()),
                payload -> new PayloadContent(
                    Files.newInputStream(fixture.paths().get(payload.slot())),
                    payload.mimeType()
                ),
                snapshot -> {
                    fragmentsProbed.set(true);
                    byte[] fragmentsBytes = Files.readAllBytes(snapshot.path());
                    return new FragmentsProbeResult(
                        generatedComponents(componentCount),
                        24,
                        BOUNDS,
                        sha256(fragmentsBytes),
                        fragmentsBytes.length,
                        Map.of()
                    );
                }
            );

        assertThat(fragmentsProbed).isTrue();
        assertThat(result.componentCount()).isEqualTo(componentCount);
        assertThat(result.payloads()).hasSize(8);
        assertThat(result.projectionSeed().components())
            .hasSize(componentCount)
            .isSortedAccordingTo(
                java.util.Comparator.comparingLong(
                    ComponentProjectionSeed.Component::localId
                )
            );
        assertThat(result.projectionSeed().components().get(0))
            .isEqualTo(new ComponentProjectionSeed.Component(
                1,
                stableId(1),
                "Name-1",
                "IfcWall",
                "WALL_TYPE",
                "Level 01"
            ));
        assertThat(result.projectionSeed().components().get(componentCount - 1))
            .isEqualTo(new ComponentProjectionSeed.Component(
                componentCount,
                stableId(componentCount),
                "Name-" + componentCount,
                "IfcWall",
                "WALL_TYPE",
                "Level 01"
            ));
    }

    @Test
    void tokenBudgetsCanRepresentEveryDeclaredStructuralUpperBound() {
        long componentFloor = 9L
            + 8L * BimArtifactSemanticValidator.MAX_COMPONENTS;
        long propertiesFloor = 7L
            + 12L * BimArtifactSemanticValidator.MAX_PROPERTY_RECORDS;
        long relationsFloor = 10L
            + 13L * BimArtifactSemanticValidator.MAX_SPATIAL_NODES
            + 9L * BimArtifactSemanticValidator.MAX_RELATIONS
            + BimArtifactSemanticValidator.MAX_RELATION_TARGETS;

        assertThat(BimArtifactSemanticValidator.MAX_COMPONENT_INDEX_JSON_TOKENS)
            .isGreaterThanOrEqualTo(componentFloor);
        assertThat(BimArtifactSemanticValidator.MAX_PROPERTIES_JSON_TOKENS)
            .isGreaterThanOrEqualTo(propertiesFloor);
        assertThat(BimArtifactSemanticValidator.MAX_RELATIONS_JSON_TOKENS)
            .isGreaterThanOrEqualTo(relationsFloor);
        assertThat(BimArtifactSemanticValidator.MAX_TOTAL_JSON_TOKENS)
            .isGreaterThanOrEqualTo(
                componentFloor + propertiesFloor + relationsFloor
            );
    }

    @Test
    void defaultPropertiesBudgetCoversTheMeasuredIfcReferenceEnvelope() {
        assertThat(BimArtifactSemanticValidator.MAX_PROPERTIES_JSON_TOKENS)
            .isGreaterThanOrEqualTo(4_500_000L);
        assertThat(
            BimArtifactSemanticValidator.MAX_PROPERTIES_JSON_TEXT_CHARACTERS
        ).isGreaterThanOrEqualTo(20L * 1024 * 1024);
    }

    @Test
    void validatesOneRelationWithHundredThousandSimultaneousTargets()
        throws Exception {
        int componentCount = 100_000;
        FileFixture fixture = writeLargeValidFixture(
            tempDirectory,
            componentCount,
            LargeRelationShape.ONE_RELATION_WITH_ALL_TARGETS,
            0
        );

        assertThat(validate(fixture, componentCount).componentCount())
            .isEqualTo(componentCount);
    }

    @Test
    void validatesHundredThousandRecoveryIdsInBothQualityCollections()
        throws Exception {
        int componentCount = 100_000;
        FileFixture fixture = writeLargeValidFixture(
            tempDirectory,
            componentCount,
            LargeRelationShape.ONE_RELATION_PER_COMPONENT,
            componentCount
        );

        assertThat(validate(fixture, componentCount).componentCount())
            .isEqualTo(componentCount);
    }

    @Test
    void verifiesTheStreamedJsonChecksumBeforeSemanticValidation()
        throws Exception {
        Fixture fixture = validFixture();
        byte[] tampered = fixture.bytes()
            .get(BimArtifactPayloadSlot.COMPONENT_INDEX)
            .clone();
        int schemaMarker = new String(tampered, StandardCharsets.UTF_8)
            .indexOf("bim-lw-component-index/1");
        tampered[schemaMarker] = (byte) 'x';

        assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                new ByteArrayInputStream(
                    payload.slot() == BimArtifactPayloadSlot.COMPONENT_INDEX
                        ? tampered
                        : fixture.bytes().get(payload.slot())
                ),
                payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_PAYLOAD_CHECKSUM_MISMATCH")
        );
    }

    @Test
    void rejectsAComponentIndexAboveTheIndependentComponentLimit()
        throws Exception {
        String denseTail = "0,".repeat(500_000) + "0";
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.COMPONENT_INDEX,
            json("""
                {
                  "schemaVersion":"bim-lw-component-index/1",
                  "sourceSystem":"IFC_GLOBAL_ID",
                  "components":[
                    {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall"},
                    {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab"},
                    {"localId":18,"sourceStableId":"ifc-guid-door","ifcClass":"IfcDoor"}
                  ],
                  "denseTail":[%s]
                }
                """.formatted(denseTail))
        );
        AtomicInteger componentBytesRead = new AtomicInteger();
        BimArtifactSemanticValidator validator = new BimArtifactSemanticValidator(
            manifest -> true,
            new BimArtifactSemanticValidator.JsonResourceLimits(
                2_000_000,
                10_000_000,
                2,
                10,
                10,
                10,
                10
            )
        );

        assertThatThrownBy(() -> validator.validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                payload.slot() == BimArtifactPayloadSlot.COMPONENT_INDEX
                    ? countingInput(
                        fixture.bytes().get(payload.slot()),
                        componentBytesRead
                    )
                    : new ByteArrayInputStream(
                        fixture.bytes().get(payload.slot())
                    ),
                payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED")
        );
        assertThat(componentBytesRead.get())
            .isLessThan(fixture.bytes()
                .get(BimArtifactPayloadSlot.COMPONENT_INDEX)
                .length / 2);
    }

    @Test
    void rejectsPropertiesAboveTheIndependentRecordLimit() throws Exception {
        assertResourceLimit(
            validFixture(),
            new BimArtifactSemanticValidator.JsonResourceLimits(
                10_000,
                10_000_000,
                10,
                1,
                10,
                10,
                10
            )
        );
    }

    @Test
    void rejectsRelationsAboveTheIndependentRelationLimit() throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.RELATIONS,
            json("""
                {
                  "schemaVersion":"bim-lw-relations/1",
                  "spatialTree":[{
                    "localId":1,"sourceStableId":"project-guid","ifcClass":"IfcProject","name":"Project",
                    "children":[
                      {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall","name":"Wall","children":[]},
                      {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab","name":"Slab","children":[]}
                    ]
                  }],
                  "relations":[
                    {"type":"CONTAINS","fromLocalId":16,"toLocalIds":[17]},
                    {"type":"CONNECTS","fromLocalId":17,"toLocalIds":[16]}
                  ]
                }
                """)
        );

        assertResourceLimit(
            fixture,
            new BimArtifactSemanticValidator.JsonResourceLimits(
                10_000,
                10_000_000,
                10,
                10,
                10,
                1,
                10
            )
        );
    }

    @Test
    void rejectsRelationTargetsAboveTheirIndependentLimit() throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.RELATIONS,
            json("""
                {
                  "schemaVersion":"bim-lw-relations/1",
                  "spatialTree":[{
                    "localId":1,"sourceStableId":"project-guid","ifcClass":"IfcProject","name":"Project",
                    "children":[
                      {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall","name":"Wall","children":[]},
                      {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab","name":"Slab","children":[]}
                    ]
                  }],
                  "relations":[
                    {"type":"CONNECTS","fromLocalId":16,"toLocalIds":[16,17]}
                  ]
                }
                """)
        );

        assertResourceLimit(
            fixture,
            new BimArtifactSemanticValidator.JsonResourceLimits(
                10_000,
                10_000_000,
                10,
                10,
                10,
                10,
                1
            )
        );
    }

    @Test
    void rejectsSpatialNodesAboveTheirIndependentLimit() throws Exception {
        assertResourceLimit(
            validFixture(),
            new BimArtifactSemanticValidator.JsonResourceLimits(
                10_000,
                10_000_000,
                10,
                10,
                2,
                10,
                10
            )
        );
    }

    @Test
    void rejectsPropertiesThatDoNotMapExactlyToTheComponentIndex()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PROPERTIES,
            json("""
                {
                  "schemaVersion":"bim-lw-properties/1",
                  "records":[
                    {"localId":16,"sourceStableId":"ifc-guid-wall","attributes":{},"propertySets":[]},
                    {"localId":99,"sourceStableId":"ifc-guid-slab","attributes":{},"propertySets":[]}
                  ]
                }
                """)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_PROPERTIES_INVALID")
            );
    }

    @Test
    void rejectsRelationsThatReferenceAComponentOutsideTheIndex()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.RELATIONS,
            json("""
                {
                  "schemaVersion":"bim-lw-relations/1",
                  "spatialTree":[{
                    "localId":1,"sourceStableId":"project-guid","ifcClass":"IfcProject","name":"Project",
                    "children":[
                      {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall","name":"Wall","children":[]},
                      {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab","name":"Slab","children":[]}
                    ]
                  }],
                  "relations":[{"type":"CONTAINS","fromLocalId":16,"toLocalIds":[99]}]
                }
                """)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_RELATIONS_INVALID")
            );
    }

    @Test
    void rejectsFragmentsProbeThatDisagreesWithModelMetadata()
        throws Exception {
        Fixture fixture = validFixture();
        assertThatThrownBy(() -> validate(
            fixture,
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 25, BOUNDS)
        ))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_FRAGMENTS_SEMANTIC_MISMATCH")
            );
    }

    @Test
    void rejectsFragmentsProbeWhoseBoundsAloneDisagreeWithModelMetadata()
        throws Exception {
        Fixture fixture = validFixture();
        Bounds mismatchedBounds = new Bounds(
            BOUNDS.minimum(),
            new BimArtifactSemanticValidator.Vector3(10, 20, 31)
        );

        assertThatThrownBy(() -> validate(
            fixture,
            snapshot -> probeSnapshot(
                snapshot,
                COMPONENTS,
                24,
                mismatchedBounds
            )
        ))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_FRAGMENTS_SEMANTIC_MISMATCH")
            );
    }

    @Test
    void rejectsAQualityReportThatDoesNotPassEverySemanticGate()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.QUALITY_REPORT,
            json("""
                {
                  "schemaVersion":"bim-lw-quality-report/1",
                  "status":"FAIL",
                  "fragmentsGeometryComplete":true,
                  "mappingComplete":true,
                  "propertiesComplete":true,
                  "relationsComplete":true
                }
                """)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_QUALITY_REPORT_INVALID")
            );
    }

    @Test
    void rejectsAPreviewImageThatIsDecodableButHasTheWrongDimensions()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PREVIEW_IMAGE,
            png(800, 450)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_PNG_INVALID")
            );
    }

    @Test
    void rejectsAThumbnailThatIsDecodableButHasTheWrongDimensions()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.THUMBNAIL_IMAGE,
            png(511, 512)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_PNG_INVALID")
            );
    }

    @Test
    void rejectsACorrectlySizedPreviewThatContainsOnlyTheWorkerBackground()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PREVIEW_IMAGE,
            blankWorkerBackgroundPng(1600, 900)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_PNG_FOREGROUND_MISSING")
            );
    }

    @Test
    void rejectsAQualityReportWhoseVisiblePixelEvidenceDisagreesWithThePng()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.QUALITY_REPORT,
            validQualityReport(2, 1, validCoverage())
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_QUALITY_REPORT_INVALID")
            );
    }

    @Test
    void rejectsInternallyInconsistentComponentCoverageEvidence()
        throws Exception {
        String inconsistentCoverage = """
            {
              "complete":true,
              "sourceGeometryComponents":3,
              "expectedGeometryComponents":2,
              "mappedGeometryComponents":2,
              "excludedNonPickableComponents":0,
              "exclusionPolicy":"IFC_VOID_FEATURES_V1",
              "excludedComponents":[],
              "evidenceSource":"IFCOPENSHELL",
              "verificationMode":"IFCOPENSHELL_V1",
              "ifcOpenShellGeometryComplete":true,
              "recoveredGeometryComponents":0,
              "recoveredGeometryComponentIds":[]
            }
            """;
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.QUALITY_REPORT,
            validQualityReport(1, 1, inconsistentCoverage)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_QUALITY_REPORT_INVALID")
            );
    }

    @Test
    void rejectsAnExcludedComponentThatIsNotAnIfcOpeningElement()
        throws Exception {
        String invalidExclusion = """
            {
              "complete":true,
              "sourceGeometryComponents":3,
              "expectedGeometryComponents":2,
              "mappedGeometryComponents":2,
              "excludedNonPickableComponents":1,
              "exclusionPolicy":"IFC_VOID_FEATURES_V1",
              "excludedComponents":[{
                "sourceStableId":"excluded-door-guid",
                "ifcClass":"IfcDoor",
                "reason":"VOID_SUBTRACTION_FEATURE"
              }],
              "evidenceSource":"IFCOPENSHELL",
              "verificationMode":"IFCOPENSHELL_V1",
              "ifcOpenShellGeometryComplete":true,
              "recoveredGeometryComponents":0,
              "recoveredGeometryComponentIds":[]
            }
            """;
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.QUALITY_REPORT,
            validQualityReport(1, 1, invalidExclusion)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_QUALITY_REPORT_INVALID")
            );
    }

    @Test
    void rejectsPhysicalStorageCoordinatesNestedInsideJsonPayloads()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PROPERTIES,
            json("""
                {
                  "schemaVersion":"bim-lw-properties/1",
                  "records":[
                    {"localId":16,"sourceStableId":"ifc-guid-wall","attributes":{"objectKey":"projects/private.ifc"},"propertySets":[]},
                    {"localId":17,"sourceStableId":"ifc-guid-slab","attributes":{},"propertySets":[]}
                  ]
                }
                """)
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> {
                    assertThat(error.failureCode())
                        .isEqualTo("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
                    assertThat(error.getMessage())
                        .doesNotContain("projects/private.ifc");
                }
            );
    }

    @Test
    void rejectsCredentialFieldsInEveryJsonPayloadSlotWithoutEchoingThem()
        throws Exception {
        String marker = "fixture-value-that-must-not-be-echoed";
        for (BimArtifactPayloadSlot slot : Set.of(
            BimArtifactPayloadSlot.COMPONENT_INDEX,
            BimArtifactPayloadSlot.PROPERTIES,
            BimArtifactPayloadSlot.RELATIONS,
            BimArtifactPayloadSlot.MODEL_METADATA,
            BimArtifactPayloadSlot.QUALITY_REPORT
        )) {
            Fixture fixture = withPayload(
                validFixture(),
                slot,
                json("{\"clientSecret\":\"" + marker + "\"}")
            );

            assertThatThrownBy(() -> validate(fixture))
                .isInstanceOfSatisfying(
                    BimArtifactValidationException.class,
                    error -> {
                        assertThat(error.failureCode())
                            .isEqualTo("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
                        assertThat(error.getMessage()).doesNotContain(marker);
                    }
                );
        }
    }

    @Test
    void rejectsPresignedHttpsUrlsInsideJsonPayloads() throws Exception {
        String marker = "credential-marker-not-for-output";
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PROPERTIES,
            json("{\"source\":\"https://storage.invalid/object?X-Amz-Credential="
                + marker + "&X-Amz-Signature=abc\"}")
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> {
                    assertThat(error.failureCode())
                        .isEqualTo("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
                    assertThat(error.getMessage()).doesNotContain(marker);
                }
            );
    }

    @Test
    void rejectsEmbeddedStorageLocationsWithoutEchoingThem() throws Exception {
        for (String location : List.of(
            "stored at /nas/a/model.ifc",
            "copied from C:\\models\\private.ifc",
            "copied from \\\\fileserver\\share\\private.ifc",
            "mirror=file://server/private.ifc",
            "mirror=s3://private-bucket/model.ifc",
            "mirror=minio://private-bucket/model.ifc",
            "mirror=nas://fileserver/model.ifc",
            "source=https://storage.invalid/private/model.ifc"
        )) {
            Fixture fixture = withPayload(
                validFixture(),
                BimArtifactPayloadSlot.PROPERTIES,
                propertiesWithNote(location)
            );

            assertThatThrownBy(() -> validate(fixture))
                .isInstanceOfSatisfying(
                    BimArtifactValidationException.class,
                    error -> {
                        assertThat(error.failureCode())
                            .isEqualTo("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
                        assertThat(error.getMessage()).doesNotContain(location);
                    }
                );
        }
    }

    @Test
    void acceptsOrdinaryChineseDescriptionsThatAreNotStorageLocations()
        throws Exception {
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.PROPERTIES,
            propertiesWithNote("建筑模型位于地下一层，施工说明见第二章")
        );

        assertThat(validate(fixture).componentCount()).isEqualTo(2);
    }

    @Test
    void rejectsSensitiveFragmentsProbeMetadata() throws Exception {
        Fixture fixture = validFixture();
        String marker = "probe-marker-not-for-output";

        assertThatThrownBy(() -> validate(fixture, snapshot -> {
            byte[] bytes = Files.readAllBytes(snapshot.path());
            return new FragmentsProbeResult(
                COMPONENTS,
                24,
                BOUNDS,
                sha256(bytes),
                bytes.length,
                Map.of("x-amz-credential", marker)
            );
        }))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> {
                    assertThat(error.failureCode())
                        .isEqualTo("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
                    assertThat(error.getMessage()).doesNotContain(marker);
                }
            );
    }

    @Test
    void rejectsSensitiveTextInEveryPngMetadataEncoding() throws Exception {
        String marker = "png-marker-not-for-output";
        for (BimArtifactPayloadSlot slot : Set.of(
            BimArtifactPayloadSlot.THUMBNAIL_IMAGE,
            BimArtifactPayloadSlot.PREVIEW_IMAGE
        )) {
            int width = slot == BimArtifactPayloadSlot.THUMBNAIL_IMAGE
                ? 512
                : 1600;
            int height = slot == BimArtifactPayloadSlot.THUMBNAIL_IMAGE
                ? 512
                : 900;
            for (String chunkType : List.of("tEXt", "iTXt", "zTXt")) {
                Fixture fixture = withPayload(
                    validFixture(),
                    slot,
                    pngWithTextChunk(
                        png(width, height),
                        chunkType,
                        "apiKey",
                        marker
                    )
                );

                assertThatThrownBy(() -> validate(fixture))
                    .isInstanceOfSatisfying(
                        BimArtifactValidationException.class,
                        error -> {
                            assertThat(error.failureCode())
                                .isEqualTo(
                                    "BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN"
                                );
                            assertThat(error.getMessage()).doesNotContain(marker);
                        }
                    );
            }
        }
    }

    @Test
    void rejectsUnknownPngAncillaryChunksWithoutInspectingOrEchoingThem()
        throws Exception {
        String marker = "unknown-png-marker-not-for-output";
        Fixture fixture = withPayload(
            validFixture(),
            BimArtifactPayloadSlot.THUMBNAIL_IMAGE,
            pngWithRawChunk(
                png(512, 512),
                "iCCP",
                marker.getBytes(StandardCharsets.UTF_8)
            )
        );

        assertThatThrownBy(() -> validate(fixture))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> {
                    assertThat(error.failureCode())
                        .isEqualTo("BIM_LW_PNG_CHUNK_FORBIDDEN");
                    assertThat(error.getMessage()).doesNotContain(marker);
                }
            );
    }

    @Test
    void probesTheExactVerifiedFragmentsSnapshotAndDeletesItAfterValidation()
        throws Exception {
        Fixture fixture = validFixture();
        AtomicInteger fragmentsOpenCount = new AtomicInteger();
        AtomicReference<Path> snapshotPath = new AtomicReference<>();

        new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> {
                if (payload.slot() == BimArtifactPayloadSlot.FRAGMENTS_MODEL) {
                    fragmentsOpenCount.incrementAndGet();
                }
                return new PayloadContent(
                    new ByteArrayInputStream(fixture.bytes().get(payload.slot())),
                    payload.mimeType()
                );
            },
            snapshot -> {
                snapshotPath.set(snapshot.path());
                byte[] exactBytes = Files.readAllBytes(snapshot.path());
                assertThat(sha256(exactBytes)).isEqualTo(snapshot.checksum());
                assertThat(exactBytes.length).isEqualTo(snapshot.sizeBytes());
                return probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS);
            }
        );

        assertThat(fragmentsOpenCount).hasValue(1);
        assertThat(snapshotPath.get()).isNotNull();
        assertThat(snapshotPath.get()).doesNotExist();
    }

    @Test
    void rejectsAProbeThatDidNotReadTheVerifiedFragmentsSnapshot()
        throws Exception {
        Fixture fixture = validFixture();

        assertThatThrownBy(() -> validate(
            fixture,
            snapshot -> new FragmentsProbeResult(
                COMPONENTS,
                24,
                BOUNDS,
                "0".repeat(64),
                snapshot.sizeBytes(),
                Map.of()
            )
        ))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_FRAGMENTS_SNAPSHOT_MISMATCH")
            );
    }

    @Test
    void deletesTheVerifiedFragmentsSnapshotWhenTheProbeFails()
        throws Exception {
        Fixture fixture = validFixture();
        AtomicReference<Path> snapshotPath = new AtomicReference<>();
        IllegalStateException probeFailure = new IllegalStateException(
            "probe unavailable"
        );

        assertThatThrownBy(() -> validate(fixture, snapshot -> {
            snapshotPath.set(snapshot.path());
            throw probeFailure;
        }))
            .isInstanceOfSatisfying(
                BimArtifactValidationException.class,
                error -> {
                    assertThat(error.failureCode())
                        .isEqualTo("BIM_LW_FRAGMENTS_PROBE_FAILED");
                    assertThat(error).hasCause(probeFailure);
                }
            );
        assertThat(snapshotPath.get()).isNotNull();
        assertThat(snapshotPath.get()).doesNotExist();
    }

    @Test
    void keepsThePrimaryProbeFailureWhenSnapshotCleanupAlsoFails()
        throws Exception {
        Fixture fixture = validFixture();
        AtomicReference<Path> snapshotPath = new AtomicReference<>();
        BimArtifactValidationException primary =
            new BimArtifactValidationException(
                "BIM_LW_PAYLOAD_READ_FAILED",
                new IllegalStateException("ownership changed")
            );

        try {
            assertThatThrownBy(() -> validate(fixture, snapshot -> {
                snapshotPath.set(snapshot.path());
                Files.delete(snapshot.path());
                Files.createDirectory(snapshot.path());
                Files.writeString(
                    snapshot.path().resolve("cleanup-blocker"),
                    "temporary"
                );
                throw primary;
            }))
                .isSameAs(primary)
                .satisfies(error -> assertThat(error.getSuppressed())
                    .singleElement()
                    .isInstanceOf(BimArtifactValidationException.class));
        } finally {
            Path snapshot = snapshotPath.get();
            if (snapshot != null) {
                Files.deleteIfExists(snapshot.resolve("cleanup-blocker"));
                Files.deleteIfExists(snapshot);
            }
        }
    }

    @Test
    void preservesThePayloadReaderFailureAsTheSafeValidationCause()
        throws Exception {
        Fixture fixture = validFixture();
        IllegalStateException readFailure = new IllegalStateException(
            "payload unavailable"
        );

        assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> {
                throw readFailure;
            },
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> {
                assertThat(error.failureCode())
                    .isEqualTo("BIM_LW_PAYLOAD_READ_FAILED");
                assertThat(error).hasCause(readFailure);
            }
        );
    }

    @Test
    void closesFragmentsInputWhenItsMimeTypeDoesNotMatch() throws Exception {
        Fixture fixture = validFixture();
        AtomicBoolean closed = new AtomicBoolean();

        assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                closeTrackingInput(fixture.bytes().get(payload.slot()), closed),
                "application/not-fragments"
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_PAYLOAD_MIME_MISMATCH")
        );
        assertThat(closed).isTrue();
    }

    @Test
    void closesOrdinaryPayloadInputWhenItsMimeTypeDoesNotMatch()
        throws Exception {
        Fixture fixture = validFixture();
        AtomicBoolean closed = new AtomicBoolean();

        assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                payload.slot() == BimArtifactPayloadSlot.THUMBNAIL_IMAGE
                    ? closeTrackingInput(
                        fixture.bytes().get(payload.slot()),
                        closed
                    )
                    : new ByteArrayInputStream(
                        fixture.bytes().get(payload.slot())
                    ),
                payload.slot() == BimArtifactPayloadSlot.THUMBNAIL_IMAGE
                    ? "application/not-png"
                    : payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_PAYLOAD_MIME_MISMATCH")
        );
        assertThat(closed).isTrue();
    }

    @Test
    void closesJsonPayloadInputWhenItsMimeTypeDoesNotMatch() throws Exception {
        Fixture fixture = validFixture();
        AtomicBoolean closed = new AtomicBoolean();

        assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                payload.slot() == BimArtifactPayloadSlot.COMPONENT_INDEX
                    ? closeTrackingInput(
                        fixture.bytes().get(payload.slot()),
                        closed
                    )
                    : new ByteArrayInputStream(
                        fixture.bytes().get(payload.slot())
                    ),
                payload.slot() == BimArtifactPayloadSlot.COMPONENT_INDEX
                    ? "application/not-json"
                    : payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_PAYLOAD_MIME_MISMATCH")
        );
        assertThat(closed).isTrue();
    }

    @Test
    void doesNotMaskVirtualMachineErrorsFromThePayloadReader()
        throws Exception {
        Fixture fixture = validFixture();
        OutOfMemoryError fatal = new OutOfMemoryError("synthetic-fatal-error");

        assertThatThrownBy(() -> new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> {
                if (payload.slot() == BimArtifactPayloadSlot.COMPONENT_INDEX) {
                    throw fatal;
                }
                return new PayloadContent(
                    new ByteArrayInputStream(fixture.bytes().get(payload.slot())),
                    payload.mimeType()
                );
            },
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isSameAs(fatal);
    }

    private static Fixture validFixture() throws Exception {
        EnumMap<BimArtifactPayloadSlot, byte[]> bytes = new EnumMap<>(
            BimArtifactPayloadSlot.class
        );
        bytes.put(BimArtifactPayloadSlot.FRAGMENTS_MODEL, new byte[] { 1, 2, 3 });
        bytes.put(BimArtifactPayloadSlot.COMPONENT_INDEX, json("""
            {
              "schemaVersion":"bim-lw-component-index/1",
              "sourceSystem":"IFC_GLOBAL_ID",
              "components":[
                {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall"},
                {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab"}
              ]
            }
            """));
        bytes.put(BimArtifactPayloadSlot.PROPERTIES, json("""
            {
              "schemaVersion":"bim-lw-properties/1",
              "records":[
                {"localId":16,"sourceStableId":"ifc-guid-wall","attributes":{},"propertySets":[]},
                {"localId":17,"sourceStableId":"ifc-guid-slab","attributes":{},"propertySets":[]}
              ]
            }
            """));
        bytes.put(BimArtifactPayloadSlot.RELATIONS, json("""
            {
              "schemaVersion":"bim-lw-relations/1",
              "spatialTree":[{
                "localId":1,"sourceStableId":"project-guid","ifcClass":"IfcProject","name":"Project",
                "children":[
                  {"localId":16,"sourceStableId":"ifc-guid-wall","ifcClass":"IfcWall","name":"Wall","children":[]},
                  {"localId":17,"sourceStableId":"ifc-guid-slab","ifcClass":"IfcSlab","name":"Slab","children":[]}
                ]
              }],
              "relations":[{"type":"CONTAINS","fromLocalId":16,"toLocalIds":[17]}]
            }
            """));
        bytes.put(BimArtifactPayloadSlot.MODEL_METADATA, json("""
            {
              "schemaVersion":"bim-lw-model-metadata/1",
              "ifcSchema":"IFC4",
              "lengthUnit":"METRE",
              "componentCount":2,
              "geometricComponentCount":2,
              "triangleCount":24,
              "bounds":{"minimum":[0,0,0],"maximum":[10,20,30]}
            }
            """));
        bytes.put(
            BimArtifactPayloadSlot.QUALITY_REPORT,
            validQualityReport(1, 1, validCoverage())
        );
        bytes.put(BimArtifactPayloadSlot.THUMBNAIL_IMAGE, png(512, 512));
        bytes.put(BimArtifactPayloadSlot.PREVIEW_IMAGE, png(1600, 900));

        return new Fixture(manifestFor(bytes), Map.copyOf(bytes));
    }

    private static Fixture withPayload(
        Fixture source,
        BimArtifactPayloadSlot slot,
        byte[] content
    ) {
        EnumMap<BimArtifactPayloadSlot, byte[]> bytes = new EnumMap<>(
            BimArtifactPayloadSlot.class
        );
        bytes.putAll(source.bytes());
        bytes.put(slot, content);
        return new Fixture(manifestFor(bytes), Map.copyOf(bytes));
    }

    private static BimArtifactManifestV2 manifestFor(
        Map<BimArtifactPayloadSlot, byte[]> bytes
    ) {
        List<BimArtifactManifestV2.Payload> payloads =
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> {
                    byte[] content = bytes.get(slot);
                    return new BimArtifactManifestV2.Payload(
                        slot,
                        "bimart_" + sha256(("ref-" + slot).getBytes(StandardCharsets.UTF_8)),
                        sha256(content),
                        content.length,
                        slot.defaultMimeType(),
                        true
                    );
                })
                .toList();
        BimArtifactManifestV2 unsigned = new BimArtifactManifestV2(
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            new BimArtifactManifestV2.Binding(
                "project-1", "model-1", "asset-1", "file-1", "revision-1"
            ),
            new BimArtifactManifestV2.Source(
                "source-version-1", "storage-object-1", "physical-v1",
                sha256("source".getBytes(StandardCharsets.UTF_8)), 6
            ),
            new BimArtifactManifestV2.Converter(
                "THAT_OPEN_FRAGMENTS", "3.4.7", "sha256:" + "a".repeat(64)
            ),
            "b".repeat(64),
            payloads,
            "c".repeat(64),
            "d".repeat(64),
            "e".repeat(64)
        );
        BimArtifactDigestV3.Digests digests = BimArtifactDigestV3.compute(unsigned);
        return new BimArtifactManifestV2(
            unsigned.manifestSchemaVersion(),
            unsigned.binding(),
            unsigned.source(),
            unsigned.converter(),
            unsigned.configHash(),
            unsigned.payloads(),
            digests.payloadSetDigest(),
            digests.bindingManifestDigest(),
            digests.artifactSetDigest()
        );
    }

    private static BimArtifactManifestV2.Payload payload(
        Fixture fixture,
        BimArtifactPayloadSlot slot
    ) {
        return fixture.manifest().payloads().stream()
            .filter(candidate -> candidate.slot() == slot)
            .findFirst()
            .orElseThrow();
    }

    private static BimArtifactSemanticValidator.ValidationResult validate(
        Fixture fixture
    ) {
        return validate(
            fixture,
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        );
    }

    private static BimArtifactSemanticValidator.ValidationResult validate(
        Fixture fixture,
        FragmentsProbe probe
    ) {
        return new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                new ByteArrayInputStream(fixture.bytes().get(payload.slot())),
                payload.mimeType()
            ),
            probe
        );
    }

    private static BimArtifactSemanticValidator.ValidationResult validate(
        FileFixture fixture,
        int componentCount
    ) {
        return new BimArtifactSemanticValidator().validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                Files.newInputStream(fixture.paths().get(payload.slot())),
                payload.mimeType()
            ),
            snapshot -> {
                byte[] bytes = Files.readAllBytes(snapshot.path());
                return new FragmentsProbeResult(
                    generatedComponents(componentCount),
                    24,
                    BOUNDS,
                    sha256(bytes),
                    bytes.length,
                    Map.of()
                );
            }
        );
    }

    private static void assertResourceLimit(
        Fixture fixture,
        BimArtifactSemanticValidator.JsonResourceLimits limits
    ) {
        BimArtifactSemanticValidator validator = new BimArtifactSemanticValidator(
            manifest -> {
                BimArtifactDigestV3.verify(manifest);
                return true;
            },
            limits
        );
        assertThatThrownBy(() -> validator.validate(
            fixture.manifest(),
            expectedTarget(fixture.manifest()),
            payload -> new PayloadContent(
                new ByteArrayInputStream(fixture.bytes().get(payload.slot())),
                payload.mimeType()
            ),
            snapshot -> probeSnapshot(snapshot, COMPONENTS, 24, BOUNDS)
        )).isInstanceOfSatisfying(
            BimArtifactValidationException.class,
            error -> assertThat(error.failureCode())
                .isEqualTo("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED")
        );
    }

    private static FragmentsProbeResult probeSnapshot(
        FragmentsSnapshot snapshot,
        Set<ComponentIdentity> components,
        long triangleCount,
        Bounds bounds
    ) throws Exception {
        byte[] bytes = Files.readAllBytes(snapshot.path());
        return new FragmentsProbeResult(
            components,
            triangleCount,
            bounds,
            sha256(bytes),
            bytes.length,
            Map.of()
        );
    }

    private static BimArtifactSemanticValidator.ExpectedTarget expectedTarget(
        BimArtifactManifestV2 manifest
    ) {
        return new BimArtifactSemanticValidator.ExpectedTarget(
            manifest.binding(),
            manifest.source(),
            manifest.converter(),
            manifest.configHash()
        );
    }

    private static byte[] json(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static ByteArrayInputStream countingInput(
        byte[] bytes,
        AtomicInteger bytesRead
    ) {
        return new ByteArrayInputStream(bytes) {
            @Override
            public synchronized int read() {
                int value = super.read();
                if (value >= 0) bytesRead.incrementAndGet();
                return value;
            }

            @Override
            public synchronized int read(byte[] target, int offset, int length) {
                int count = super.read(target, offset, length);
                if (count > 0) bytesRead.addAndGet(count);
                return count;
            }
        };
    }

    private static ByteArrayInputStream closeTrackingInput(
        byte[] bytes,
        AtomicBoolean closed
    ) {
        return new ByteArrayInputStream(bytes) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
    }

    private static void writeComponentIndex(Path path, int componentCount)
        throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("{\"schemaVersion\":\"bim-lw-component-index/1\",");
            writer.write("\"sourceSystem\":\"IFC_GLOBAL_ID\",\"components\":[");
            for (int index = 1; index <= componentCount; index++) {
                if (index > 1) writer.write(',');
                writer.write("{\"localId\":");
                writer.write(Integer.toString(index));
                writer.write(",\"sourceStableId\":\"guid-");
                writer.write(Integer.toString(index));
                writer.write("\",\"ifcClass\":\"IfcWall\"}");
            }
            writer.write("]}");
        }
    }

    private static FileFixture writeLargeValidFixture(
        Path directory,
        int componentCount,
        LargeRelationShape relationShape,
        int recoveredGeometryComponents
    ) throws Exception {
        EnumMap<BimArtifactPayloadSlot, Path> paths = new EnumMap<>(
            BimArtifactPayloadSlot.class
        );
        for (BimArtifactPayloadSlot slot : BimArtifactPayloadSlot.requiredSlots()) {
            paths.put(slot, directory.resolve(slot.name().toLowerCase() + ".payload"));
        }
        Files.write(paths.get(BimArtifactPayloadSlot.FRAGMENTS_MODEL), new byte[] {
            1, 2, 3
        });
        writeLargeComponentIndex(
            paths.get(BimArtifactPayloadSlot.COMPONENT_INDEX),
            componentCount
        );
        writeLargeProperties(
            paths.get(BimArtifactPayloadSlot.PROPERTIES),
            componentCount
        );
        writeLargeRelations(
            paths.get(BimArtifactPayloadSlot.RELATIONS),
            componentCount,
            relationShape
        );
        Files.writeString(
            paths.get(BimArtifactPayloadSlot.MODEL_METADATA),
            "{\"schemaVersion\":\"bim-lw-model-metadata/1\","
                + "\"ifcSchema\":\"IFC4\",\"lengthUnit\":\"METRE\","
                + "\"componentCount\":" + componentCount + ','
                + "\"geometricComponentCount\":" + componentCount + ','
                + "\"triangleCount\":24,"
                + "\"bounds\":{\"minimum\":[0,0,0],"
                + "\"maximum\":[10,20,30]}}"
        );
        Files.write(
            paths.get(BimArtifactPayloadSlot.QUALITY_REPORT),
            largeQualityReport(
                componentCount,
                componentCount + 2,
                relationShape.relationCount(componentCount),
                recoveredGeometryComponents
            )
        );
        Files.write(
            paths.get(BimArtifactPayloadSlot.THUMBNAIL_IMAGE),
            png(512, 512)
        );
        Files.write(
            paths.get(BimArtifactPayloadSlot.PREVIEW_IMAGE),
            png(1600, 900)
        );
        Map<BimArtifactPayloadSlot, Path> immutablePaths = Map.copyOf(paths);
        return new FileFixture(
            manifestForPaths(immutablePaths),
            immutablePaths
        );
    }

    private static void writeLargeComponentIndex(Path path, int componentCount)
        throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("{\"schemaVersion\":\"bim-lw-component-index/1\",");
            writer.write("\"sourceSystem\":\"IFC_GLOBAL_ID\",\"components\":[");
            for (int localId = 1; localId <= componentCount; localId++) {
                if (localId > 1) writer.write(',');
                writer.write("{\"localId\":");
                writer.write(Integer.toString(localId));
                writer.write(",\"sourceStableId\":\"");
                writer.write(stableId(localId));
                writer.write("\",\"ifcClass\":\"IfcWall\"}");
            }
            writer.write("]}");
        }
    }

    private static void writeLargeProperties(Path path, int componentCount)
        throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            writer.write("{\"schemaVersion\":\"bim-lw-properties/1\",\"records\":[");
            for (int localId = 1; localId <= componentCount; localId++) {
                if (localId > 1) writer.write(',');
                writer.write("{\"localId\":");
                writer.write(Integer.toString(localId));
                writer.write(",\"sourceStableId\":\"");
                writer.write(stableId(localId));
                writer.write("\",\"attributes\":{\"Name\":\"Name-");
                writer.write(Integer.toString(localId));
                writer.write("\",\"ObjectType\":\"WALL_TYPE\"},");
                writer.write("\"propertySets\":[]}");
            }
            writer.write("]}");
        }
    }

    private static void writeLargeRelations(
        Path path,
        int componentCount,
        LargeRelationShape relationShape
    ) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path)) {
            int storeyLocalId = componentCount + 1;
            int projectLocalId = componentCount + 2;
            writer.write("{\"schemaVersion\":\"bim-lw-relations/1\",");
            writer.write("\"spatialTree\":[{\"localId\":");
            writer.write(Integer.toString(projectLocalId));
            writer.write(",\"sourceStableId\":null,\"ifcClass\":\"IfcProject\",");
            writer.write("\"name\":\"Project\",\"children\":[{\"localId\":");
            writer.write(Integer.toString(storeyLocalId));
            writer.write(",\"sourceStableId\":null,");
            writer.write("\"ifcClass\":\"IfcBuildingStorey\",");
            writer.write("\"name\":\"Level 01\",\"children\":[");
            for (int localId = 1; localId <= componentCount; localId++) {
                if (localId > 1) writer.write(',');
                writer.write("{\"localId\":");
                writer.write(Integer.toString(localId));
                writer.write(",\"sourceStableId\":\"");
                writer.write(stableId(localId));
                writer.write("\",\"ifcClass\":\"IfcWall\",");
                writer.write("\"name\":\"Spatial Wall\",\"children\":[]}");
            }
            writer.write("]}]}],\"relations\":[");
            relationShape.writeRelations(writer, componentCount);
            writer.write("]}");
        }
    }

    private static byte[] largeQualityReport(
        int componentCount,
        int spatialNodeCount,
        int relationCount,
        int recoveredGeometryComponents
    ) {
        StringBuilder recoveredIds = new StringBuilder();
        for (int localId = 1; localId <= recoveredGeometryComponents; localId++) {
            if (localId > 1) recoveredIds.append(',');
            recoveredIds.append('"').append(stableId(localId)).append('"');
        }
        boolean ifcOpenShellComplete = recoveredGeometryComponents == 0;
        String evidenceSource = ifcOpenShellComplete
            ? "IFCOPENSHELL"
            : "IFCOPENSHELL_PLUS_FRAGMENTS";
        String verificationMode = ifcOpenShellComplete
            ? "IFCOPENSHELL_V1"
            : "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1";
        String warnings = ifcOpenShellComplete
            ? ""
            : "\"IFCOPENSHELL_GEOMETRY_RECOVERED_BY_FRAGMENTS\"";
        return json("""
            {
              "schemaVersion":"bim-lw-quality-report/1",
              "status":"PASS",
              "verificationMode":"%s",
              "ifcOpenShellGeometryComplete":%s,
              "fragmentsGeometryComplete":true,
              "recoveredGeometryComponents":%d,
              "recoveredGeometryComponentIds":[%s],
              "mappingComplete":true,
              "propertiesComplete":true,
              "relationsComplete":true,
              "warnings":[%s],
              "geometry":{"nonEmpty":true,"triangleCount":24},
              "componentCoverage":{
                "complete":true,
                "sourceGeometryComponents":%d,
                "expectedGeometryComponents":%d,
                "mappedGeometryComponents":%d,
                "excludedNonPickableComponents":0,
                "exclusionPolicy":"IFC_VOID_FEATURES_V1",
                "excludedComponents":[],
                "evidenceSource":"%s",
                "verificationMode":"%s",
                "ifcOpenShellGeometryComplete":%s,
                "recoveredGeometryComponents":%d,
                "recoveredGeometryComponentIds":[%s]
              },
              "properties":{"recordCount":%d,"complete":true},
              "relations":{
                "complete":true,"queryable":true,"assignmentComplete":true,
                "spatialRootCount":1,"spatialNodeCount":%d,"maxDepth":3,
                "relationCount":%d,
                "spatiallyAssignedPickableComponents":%d,
                "unassignedPickableComponents":0
              },
              "images":{
                "thumbnail":{"width":512,"height":512,"renderedTriangleCount":24,"visiblePixelCount":1},
                "preview":{"width":1600,"height":900,"renderedTriangleCount":24,"visiblePixelCount":1,"actualFragmentsSurfaceRender":true}
              }
            }
            """.formatted(
                verificationMode,
                ifcOpenShellComplete,
                recoveredGeometryComponents,
                recoveredIds,
                warnings,
                componentCount,
                componentCount,
                componentCount,
                evidenceSource,
                verificationMode,
                ifcOpenShellComplete,
                recoveredGeometryComponents,
                recoveredIds,
                componentCount,
                spatialNodeCount,
                relationCount,
                componentCount
            ));
    }

    private static Set<ComponentIdentity> generatedComponents(int componentCount) {
        return new AbstractSet<>() {
            @Override
            public Iterator<ComponentIdentity> iterator() {
                return new Iterator<>() {
                    private int nextLocalId = 1;

                    @Override
                    public boolean hasNext() {
                        return nextLocalId <= componentCount;
                    }

                    @Override
                    public ComponentIdentity next() {
                        if (!hasNext()) throw new NoSuchElementException();
                        int localId = nextLocalId++;
                        return new ComponentIdentity(
                            localId,
                            stableId(localId),
                            "IfcWall"
                        );
                    }
                };
            }

            @Override
            public int size() {
                return componentCount;
            }
        };
    }

    private static String stableId(int localId) {
        String digits = Integer.toString(localId);
        return "G" + "0".repeat(21 - digits.length()) + digits;
    }

    private static BimArtifactManifestV2 manifestForPaths(
        Map<BimArtifactPayloadSlot, Path> paths
    ) throws Exception {
        List<BimArtifactManifestV2.Payload> payloads =
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> {
                    try {
                        Path path = paths.get(slot);
                        return new BimArtifactManifestV2.Payload(
                            slot,
                            "bimart_" + sha256(
                                ("large-ref-" + slot).getBytes(StandardCharsets.UTF_8)
                            ),
                            sha256(path),
                            Files.size(path),
                            slot.defaultMimeType(),
                            true
                        );
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    }
                })
                .toList();
        BimArtifactManifestV2 unsigned = new BimArtifactManifestV2(
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            new BimArtifactManifestV2.Binding(
                "project-1", "model-1", "asset-1", "file-1", "revision-1"
            ),
            new BimArtifactManifestV2.Source(
                "source-version-1",
                "storage-object-1",
                "physical-v1",
                sha256("source".getBytes(StandardCharsets.UTF_8)),
                6
            ),
            new BimArtifactManifestV2.Converter(
                "THAT_OPEN_FRAGMENTS", "3.4.7", "sha256:" + "a".repeat(64)
            ),
            "b".repeat(64),
            payloads,
            "c".repeat(64),
            "d".repeat(64),
            "e".repeat(64)
        );
        BimArtifactDigestV3.Digests digests = BimArtifactDigestV3.compute(unsigned);
        return new BimArtifactManifestV2(
            unsigned.manifestSchemaVersion(),
            unsigned.binding(),
            unsigned.source(),
            unsigned.converter(),
            unsigned.configHash(),
            unsigned.payloads(),
            digests.payloadSetDigest(),
            digests.bindingManifestDigest(),
            digests.artifactSetDigest()
        );
    }

    private static BimArtifactManifestV2 manifestReplacingPayload(
        BimArtifactManifestV2 source,
        BimArtifactPayloadSlot slot,
        String checksum,
        long sizeBytes
    ) {
        List<BimArtifactManifestV2.Payload> payloads = source.payloads().stream()
            .map(payload -> payload.slot() == slot
                ? new BimArtifactManifestV2.Payload(
                    payload.slot(),
                    payload.artifactRef(),
                    checksum,
                    sizeBytes,
                    payload.mimeType(),
                    payload.bindingNeutral()
                )
                : payload)
            .toList();
        BimArtifactManifestV2 unsigned = new BimArtifactManifestV2(
            source.manifestSchemaVersion(),
            source.binding(),
            source.source(),
            source.converter(),
            source.configHash(),
            payloads,
            source.payloadSetDigest(),
            source.bindingManifestDigest(),
            source.artifactSetDigest()
        );
        BimArtifactDigestV3.Digests digests = BimArtifactDigestV3.compute(unsigned);
        return new BimArtifactManifestV2(
            unsigned.manifestSchemaVersion(),
            unsigned.binding(),
            unsigned.source(),
            unsigned.converter(),
            unsigned.configHash(),
            unsigned.payloads(),
            digests.payloadSetDigest(),
            digests.bindingManifestDigest(),
            digests.artifactSetDigest()
        );
    }

    private static byte[] propertiesWithNote(String note) {
        String escaped = note
            .replace("\\", "\\\\")
            .replace("\"", "\\\"");
        return json("""
            {
              "schemaVersion":"bim-lw-properties/1",
              "records":[
                {"localId":16,"sourceStableId":"ifc-guid-wall","attributes":{"note":"%s"},"propertySets":[]},
                {"localId":17,"sourceStableId":"ifc-guid-slab","attributes":{},"propertySets":[]}
              ]
            }
            """.formatted(escaped));
    }

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = workerBackground(width, height);
        image.setRGB(width / 2, height / 2, 0xff3084c5);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "PNG", output);
        return output.toByteArray();
    }

    private static byte[] blankWorkerBackgroundPng(int width, int height)
        throws Exception {
        BufferedImage image = workerBackground(width, height);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "PNG", output);
        return output.toByteArray();
    }

    private static BufferedImage workerBackground(int width, int height) {
        BufferedImage image = new BufferedImage(
            width,
            height,
            BufferedImage.TYPE_INT_ARGB
        );
        for (int row = 0; row < height; row++) {
            double blend = (double) row / Math.max(1, height - 1);
            int red = (int) Math.round(244 - blend * 18);
            int green = (int) Math.round(248 - blend * 18);
            int blue = (int) Math.round(252 - blend * 14);
            int argb = 0xff000000 | (red << 16) | (green << 8) | blue;
            for (int column = 0; column < width; column++) {
                image.setRGB(column, row, argb);
            }
        }
        return image;
    }

    private static String validCoverage() {
        return """
            {
              "complete":true,
              "sourceGeometryComponents":2,
              "expectedGeometryComponents":2,
              "mappedGeometryComponents":2,
              "excludedNonPickableComponents":0,
              "exclusionPolicy":"IFC_VOID_FEATURES_V1",
              "excludedComponents":[],
              "evidenceSource":"IFCOPENSHELL",
              "verificationMode":"IFCOPENSHELL_V1",
              "ifcOpenShellGeometryComplete":true,
              "recoveredGeometryComponents":0,
              "recoveredGeometryComponentIds":[]
            }
            """;
    }

    private static byte[] validQualityReport(
        long thumbnailVisiblePixels,
        long previewVisiblePixels,
        String coverage
    ) {
        return validQualityReport(
            thumbnailVisiblePixels,
            previewVisiblePixels,
            coverage,
            3,
            2
        );
    }

    private static byte[] validQualityReport(
        long thumbnailVisiblePixels,
        long previewVisiblePixels,
        String coverage,
        int spatialNodeCount,
        int maxDepth
    ) {
        return json("""
            {
              "schemaVersion":"bim-lw-quality-report/1",
              "status":"PASS",
              "verificationMode":"IFCOPENSHELL_V1",
              "ifcOpenShellGeometryComplete":true,
              "fragmentsGeometryComplete":true,
              "recoveredGeometryComponents":0,
              "recoveredGeometryComponentIds":[],
              "mappingComplete":true,
              "propertiesComplete":true,
              "relationsComplete":true,
              "warnings":[],
              "geometry":{"nonEmpty":true,"triangleCount":24},
              "componentCoverage":%s,
              "properties":{"recordCount":2,"complete":true},
              "relations":{
                "complete":true,"queryable":true,"assignmentComplete":true,
                "spatialRootCount":1,"spatialNodeCount":%d,"maxDepth":%d,
                "relationCount":1,"spatiallyAssignedPickableComponents":2,
                "unassignedPickableComponents":0
              },
              "images":{
                "thumbnail":{"width":512,"height":512,"renderedTriangleCount":24,"visiblePixelCount":%d},
                "preview":{"width":1600,"height":900,"renderedTriangleCount":24,"visiblePixelCount":%d,"actualFragmentsSurfaceRender":true}
              }
            }
            """.formatted(
                coverage,
                spatialNodeCount,
                maxDepth,
                thumbnailVisiblePixels,
                previewVisiblePixels
            ));
    }

    private static byte[] pngWithTextChunk(
        byte[] source,
        String chunkType,
        String keyword,
        String value
    ) throws IOException {
        byte[] data = switch (chunkType) {
            case "tEXt" -> concatenate(
                keyword.getBytes(StandardCharsets.ISO_8859_1),
                new byte[] { 0 },
                value.getBytes(StandardCharsets.ISO_8859_1)
            );
            case "iTXt" -> concatenate(
                keyword.getBytes(StandardCharsets.ISO_8859_1),
                new byte[] { 0, 0, 0, 0, 0 },
                value.getBytes(StandardCharsets.UTF_8)
            );
            case "zTXt" -> concatenate(
                keyword.getBytes(StandardCharsets.ISO_8859_1),
                new byte[] { 0, 0 },
                deflate(value.getBytes(StandardCharsets.ISO_8859_1))
            );
            default -> throw new IllegalArgumentException("unsupported chunk");
        };
        return pngWithRawChunk(source, chunkType, data);
    }

    private static byte[] pngWithRawChunk(
        byte[] source,
        String chunkType,
        byte[] data
    ) throws IOException {
        byte[] type = chunkType.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(data);
        ByteArrayOutputStream chunkBytes = new ByteArrayOutputStream();
        try (DataOutputStream chunk = new DataOutputStream(chunkBytes)) {
            chunk.writeInt(data.length);
            chunk.write(type);
            chunk.write(data);
            chunk.writeInt((int) crc.getValue());
        }
        int iendOffset = source.length - 12;
        return concatenate(
            java.util.Arrays.copyOf(source, iendOffset),
            chunkBytes.toByteArray(),
            java.util.Arrays.copyOfRange(source, iendOffset, source.length)
        );
    }

    private static byte[] deflate(byte[] value) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(output)) {
            deflater.write(value);
        }
        return output.toByteArray();
    }

    private static byte[] concatenate(byte[]... values) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] value : values) {
            output.write(value);
        }
        return output.toByteArray();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) >= 0;) {
                if (count > 0) digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private record Fixture(
        BimArtifactManifestV2 manifest,
        Map<BimArtifactPayloadSlot, byte[]> bytes
    ) {
    }

    private record FileFixture(
        BimArtifactManifestV2 manifest,
        Map<BimArtifactPayloadSlot, Path> paths
    ) {
    }

    private enum LargeRelationShape {
        ONE_RELATION_PER_COMPONENT,
        ONE_RELATION_WITH_ALL_TARGETS;

        private int relationCount(int componentCount) {
            return this == ONE_RELATION_PER_COMPONENT ? componentCount : 1;
        }

        private void writeRelations(BufferedWriter writer, int componentCount)
            throws IOException {
            if (this == ONE_RELATION_WITH_ALL_TARGETS) {
                writer.write("{\"type\":\"CONNECTS\",\"fromLocalId\":1,");
                writer.write("\"toLocalIds\":[");
                for (int localId = 1; localId <= componentCount; localId++) {
                    if (localId > 1) writer.write(',');
                    writer.write(Integer.toString(localId));
                }
                writer.write("]}");
                return;
            }
            for (int localId = 1; localId <= componentCount; localId++) {
                if (localId > 1) writer.write(',');
                writer.write("{\"type\":\"CONNECTS\",\"fromLocalId\":");
                writer.write(Integer.toString(localId));
                writer.write(",\"toLocalIds\":[");
                writer.write(Integer.toString(localId));
                writer.write("]}");
            }
        }
    }
}
