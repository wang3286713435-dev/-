package com.zhuoyu.delivery.datasteward.nas.metadata;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ProjectMetadataCodecTest {
    final ProjectMetadataCodec codec = new ProjectMetadataCodec(new ObjectMapper());
    static ProjectMetadataDocument document() {
        return new ProjectMetadataDocument(1, 51, "ZY-0051", "\u9879\u76eeA", null, null,
            "CNY", null, null, null, null, 1, Instant.parse("2026-11-05T00:00:00Z"));
    }
    String json() throws Exception { return new String(codec.encode(document()), StandardCharsets.UTF_8); }
    void rejects(String text) {
        assertThrows(MetadataFailure.class, () -> codec.decode(text.getBytes(StandardCharsets.UTF_8)));
    }
    @Test void roundTripPreservesUnsetValuesAndCallerVersionTime() throws Exception {
        var value=codec.decode(codec.encode(document()));assertEquals(document(), value);
        assertNull(value.projectProgressPercent());assertNull(value.budgetAmount());
        assertTrue(json().contains("\"documentType\":\"ZHUOYU_PROJECT_ATTRIBUTES\""));
        assertArrayEquals(codec.encode(value),codec.encode(value));
    }
    @Test void decimalBoundsAndExactTwoPlaceNormalizationMatchProfileStorage() throws Exception {
        var value=new ProjectMetadataDocument(1,51,"ZY-0051","Name",new BigDecimal("99.99"),
            new BigDecimal("9999999999999999.99"),"CNY","Client","Person",LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),3,document().updatedAt());
        assertEquals(value,codec.decode(codec.encode(value)));
        rejects(json().replace("\"budgetAmount\":null","\"budgetAmount\":10000000000000000"));
        rejects(json().replace("\"budgetAmount\":null","\"budgetAmount\":0.001"));
        rejects(json().replace("\"projectProgressPercent\":null","\"projectProgressPercent\":100.01"));
        rejects(json().replace("\"projectProgressPercent\":null","\"projectProgressPercent\":-1"));
    }
    @Test void unknownSecretFieldsDuplicatesAndTrailingValuesAreRejected() throws Exception {
        String text=json();rejects(text.substring(0,text.lastIndexOf('}'))+",\"password\":\"secret\"}");
        rejects(text.replace("\"projectId\":51","\"projectId\":51,\"projectId\":51"));
        rejects(text+" {}");rejects(text.replace("\"schemaVersion\":1","\"schemaVersion\":2"));
        rejects(text.replace("ZHUOYU_PROJECT_ATTRIBUTES","OTHER"));
    }
    @Test void strictTypesBoundsAndFiniteNumbersAreRequired() throws Exception {
        String text=json();
        for(String value:new String[]{"NaN","Infinity","1e99999","\"12.00\"","true","{}","[]"})
            rejects(text.replace("\"budgetAmount\":null","\"budgetAmount\":"+value));
        for(String value:new String[]{"0","-1","9223372036854775808","51.0","\"51\"","true"})
            rejects(text.replace("\"projectId\":51","\"projectId\":"+value));
    }
    @Test void boundedInputInvalidUtf8AndDeepNestedValuesFailClosed() throws Exception {
        assertEquals(MetadataFailure.Reason.DOCUMENT_TOO_LARGE,
            assertThrows(MetadataFailure.class,()->codec.decode(new byte[ProjectMetadataCodec.MAX_BYTES+1])).reason());
        assertThrows(MetadataFailure.class,()->codec.decode(new byte[]{(byte)0xc3,0x28}));
        rejects(json().replace("\"contractClientName\":null","\"contractClientName\":"+"[".repeat(32)+"0"+"]".repeat(32)));
        rejects(json().replace("\"responsiblePerson\":null","\"responsiblePerson\":\"\\uD800\""));
    }
    @Test void datesTextAndRequiredFieldsCannotBeCoerced() throws Exception {
        String text=json();rejects(text.replace("\"plannedStartDate\":null","\"plannedStartDate\":\"2026-02-30\""));
        rejects(text.replace("\"projectCode\":\"ZY-0051\",",""));
        rejects(text.replace("\"currencyCode\":\"CNY\"","\"currencyCode\":\"cn y\""));
        rejects(text.replace("\"version\":1","\"version\":0"));
        rejects(text.replace("2026-11-05T00:00:00Z","2026-11-05"));
        rejects(text.replace("\"contractClientName\":null","\"contractClientName\":\"a\\nb\""));
    }
    @Test void profileTextLengthsAndCurrencyContractAreStrict() throws Exception {
        String text=json().replace("项目A", "P".repeat(255));
        assertEquals(255,codec.decode(text.getBytes(StandardCharsets.UTF_8)).projectName().length());
        rejects(text.replace("P".repeat(255),"P".repeat(256)));
        for(String value:new String[]{"C","CNYX","C1Y","CN_","cny"})
            rejects(json().replace("\"currencyCode\":\"CNY\"","\"currencyCode\":\""+value+"\""));
    }
}
