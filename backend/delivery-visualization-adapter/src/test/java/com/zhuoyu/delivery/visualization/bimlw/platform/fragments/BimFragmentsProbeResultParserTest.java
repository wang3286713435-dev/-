package com.zhuoyu.delivery.visualization.bimlw.platform.fragments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BimFragmentsProbeResultParserTest {

    private static final String SHA = "a".repeat(64);
    private static final String WORKER = "sha256:" + "b".repeat(64);

    @Test
    void parsesTheExactFrozenProbeSchema() {
        BimFragmentsProbeResult result = new BimFragmentsProbeResultParser()
            .parse(validJson().getBytes(StandardCharsets.UTF_8), SHA, 955L, WORKER);

        assertThat(result.schemaVersion()).isEqualTo("bim-lw-fragments-probe/1");
        assertThat(result.workerBuildId()).isEqualTo(WORKER);
        assertThat(result.inputSha256()).isEqualTo(SHA);
        assertThat(result.inputSizeBytes()).isEqualTo(955L);
        assertThat(result.safeMetadataEvidence()).isTrue();
        assertThat(result.components()).containsExactly(
            new BimFragmentsProbeResult.ComponentIdentity(
                16L,
                "1YvctVUK5A9uCtEqgw4Gxb",
                "IfcBuildingElementProxy"
            )
        );
        assertThat(result.triangleCount()).isEqualTo(12L);
        assertThat(result.bounds().minimum()).isEqualTo(
            new BimFragmentsProbeResult.Vector3(0.0, -3.0, -1.0)
        );
        assertThat(result.bounds().maximum()).isEqualTo(
            new BimFragmentsProbeResult.Vector3(2.0, 0.0, 0.0)
        );
    }

    @Test
    void rejectsUnknownAndDuplicateFields() {
        BimFragmentsProbeResultParser parser = new BimFragmentsProbeResultParser();
        String unknown = validJson().replace(
            "\"triangleCount\":12",
            "\"projectId\":503,\"triangleCount\":12"
        );
        assertThatThrownBy(() -> parser.parse(
            unknown.getBytes(StandardCharsets.UTF_8),
            SHA,
            955L,
            WORKER
        )).isInstanceOf(BimFragmentsProbeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");

        String duplicate = validJson().replace(
            "\"schemaVersion\":\"bim-lw-fragments-probe/1\"",
            "\"schemaVersion\":\"bim-lw-fragments-probe/1\"," +
                "\"schemaVersion\":\"bim-lw-fragments-probe/1\""
        );
        assertThatThrownBy(() -> parser.parse(
            duplicate.getBytes(StandardCharsets.UTF_8),
            SHA,
            955L,
            WORKER
        )).isInstanceOf(BimFragmentsProbeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
    }

    @Test
    void rejectsDuplicateComponentsAndNonFiniteOrDegenerateBounds() {
        BimFragmentsProbeResultParser parser = new BimFragmentsProbeResultParser();
        String duplicateComponent = validJson().replace(
            "}],\n  \"triangleCount\"",
            "},{\"localId\":17,\"sourceStableId\":" +
                "\"1YvctVUK5A9uCtEqgw4Gxb\",\"ifcClass\":\"IfcDoor\"}]," +
                "\n  \"triangleCount\""
        );
        assertThatThrownBy(() -> parser.parse(
            duplicateComponent.getBytes(StandardCharsets.UTF_8),
            SHA,
            955L,
            WORKER
        )).isInstanceOf(BimFragmentsProbeException.class);

        for (String maximum : new String[] {"[1e10000,0,0]", "[0,0,0]"}) {
            String invalidBounds = validJson().replace("[2,0,0]", maximum);
            assertThatThrownBy(() -> parser.parse(
                invalidBounds.getBytes(StandardCharsets.UTF_8),
                SHA,
                955L,
                WORKER
            )).isInstanceOf(BimFragmentsProbeException.class);
        }
    }

    @Test
    void rejectsComponentTextOutsideTheFrozenNodeProtocol() {
        BimFragmentsProbeResultParser parser = new BimFragmentsProbeResultParser();
        String invalidIfcClass = validJson().replace(
            "IfcBuildingElementProxy",
            "https://minio.internal/model"
        );
        assertThatThrownBy(() -> parser.parse(
            invalidIfcClass.getBytes(StandardCharsets.UTF_8),
            SHA,
            955L,
            WORKER
        )).isInstanceOf(BimFragmentsProbeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");

        String controlCharacter = validJson().replace(
            "1YvctVUK5A9uCtEqgw4Gxb",
            "GUID-A\\u0000hidden"
        );
        assertThatThrownBy(() -> parser.parse(
            controlCharacter.getBytes(StandardCharsets.UTF_8),
            SHA,
            955L,
            WORKER
        )).isInstanceOf(BimFragmentsProbeException.class)
            .hasMessage("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
    }

    private static String validJson() {
        return """
            {
              "schemaVersion":"bim-lw-fragments-probe/1",
              "workerBuildId":"%s",
              "input":{"sha256":"%s","sizeBytes":955},
              "safeMetadataEvidence":{
                "schemaVersion":"bim-lw-safe-metadata-evidence/1",
                "scanned":true,
                "violations":0
              },
              "components":[{
                "localId":16,
                "sourceStableId":"1YvctVUK5A9uCtEqgw4Gxb",
                "ifcClass":"IfcBuildingElementProxy"
              }],
              "triangleCount":12,
              "bounds":{"minimum":[0,-3,-1],"maximum":[2,0,0]}
            }
            """.formatted(WORKER, SHA);
    }
}
