package com.zhuoyu.delivery.shared.contract.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class BimProfileContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void readsLegacyIfcBimAsCanonicalBimView() {
        assertThat(BimProfile.fromWireValue("IFC_BIM")).isEqualTo(BimProfile.BIM_VIEW);
        assertThat(BimProfile.BIM_VIEW.wireValue()).isEqualTo("BIM_VIEW");
    }

    @Test
    void rejectsUnknownOrBlankProfileValues() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimProfile.fromWireValue("FULL_BIM"));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimProfile.fromWireValue(" "));
    }

    @Test
    void jacksonReadsLegacyValueAndOnlyWritesCanonicalValue() throws Exception {
        BimProfile profile = objectMapper.readValue("\"IFC_BIM\"", BimProfile.class);

        assertThat(profile).isEqualTo(BimProfile.BIM_VIEW);
        assertThat(objectMapper.writeValueAsString(profile)).isEqualTo("\"BIM_VIEW\"");
    }
}
