package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BimLwMacLegacyIfcHeaderTest {
    private static final String PREFIX = "ISO-10303-21;\nHEADER;\n"
        + "FILE_DESCRIPTION(('ViewDefinition [CoordinationView]'),'2;1');\n"
        + "FILE_NAME('file.ifc','',(''),(''),'','','');\n";
    private static final String SUFFIX = "ENDSEC;\nDATA;\n#1=IFCPROJECT(";

    @Test
    void acceptsOnlyACompleteStepHeaderWithAnExplicitIfcSchema() {
        for (var schema : new String[]{"IFC2X3", "IFC4", "IFC4X3_ADD2"}) {
            assertThat(matches(PREFIX + "/* comment */FILE_SCHEMA(('" + schema + "'));\n" + SUFFIX)).isTrue();
        }
        assertThat(matches(PREFIX + "FILE_SCHEMA(('AUTOMOTIVE_DESIGN'));\n" + SUFFIX)).isFalse();
        assertThat(matches(PREFIX + "FILE_SCHEMA(('IFC4_OTHER'));\n" + SUFFIX)).isFalse();
        assertThat(matches("ISO-10303-21;")).isFalse();
        assertThat(matches(PREFIX + "FILE_SCHEMA(('IFC4'));\nENDSEC;")).isFalse();
    }

    @Test
    void matchesTheMaterializersOffsetZeroGateAndRequiresAnIfcEntityStart() {
        var source = PREFIX + "FILE_SCHEMA(('IFC4'));\n" + SUFFIX;
        assertThat(matches("\ufeff" + source)).isFalse();
        assertThat(matches(" " + source)).isFalse();
        assertThat(matches("/* before magic */" + source)).isFalse();
        assertThat(matches(source.replace("#1=IFCPROJECT(", "#"))).isFalse();
        assertThat(matches(source.replace("#1=IFCPROJECT(", "#1=AUTOMOTIVE("))).isFalse();
    }

    @Test
    void schemaInsideCommentOrStringIsNotEvidenceAndOversizedReadIsRejected() {
        assertThat(matches(PREFIX + "/* FILE_SCHEMA(('IFC4')); */\n" + SUFFIX)).isFalse();
        assertThat(matches(PREFIX + "FILE_SCHEMA(('IFC4')); FILE_SCHEMA(('IFC2X3'));" + SUFFIX)).isFalse();
        assertThat(matches(PREFIX.replace("file.ifc", "FILE_SCHEMA((''IFC4''));") + SUFFIX)).isFalse();
        assertThat(matches(" ".repeat(16_385) + PREFIX + "FILE_SCHEMA(('IFC4'));" + SUFFIX)).isFalse();
    }

    private static boolean matches(String value) {
        return BimLwMacLegacyIfcHeader.matches(value.getBytes(StandardCharsets.UTF_8));
    }
}
