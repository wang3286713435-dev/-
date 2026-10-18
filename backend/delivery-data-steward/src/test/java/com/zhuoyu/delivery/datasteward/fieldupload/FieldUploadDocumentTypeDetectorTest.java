package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class FieldUploadDocumentTypeDetectorTest {

    private final FieldUploadDocumentTypeDetector detector =
        new FieldUploadDocumentTypeDetector();

    @Test
    void detectsOoxmlZipTextIfcRevitUnknownAndExecutableContent() throws Exception {
        assertType("report.docx", zip(Map.of(
            "[Content_Types].xml", "types", "word/document.xml", "document"
        )), "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        assertType("ledger.xlsx", zip(Map.of(
            "[Content_Types].xml", "types", "xl/workbook.xml", "workbook"
        )), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertType("briefing.pptx", zip(Map.of(
            "[Content_Types].xml", "types", "ppt/presentation.xml", "presentation"
        )), "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        assertType("archive.zip", zip(Map.of("folder/readme.txt", "safe")),
            "application/zip");
        assertType("model.ifc", "ISO-10303-21;\nHEADER;\nENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;"
            .getBytes(StandardCharsets.US_ASCII), "application/ifc");
        assertType("notes.txt", "plain project note\n".getBytes(StandardCharsets.UTF_8),
            "text/plain");
        assertType("unknown.bin", new byte[]{1, 3, 5, 7, 9, 0, 2},
            "application/octet-stream");
        assertType("tool.exe", new byte[]{'M', 'Z', 0, 0, 1, 2, 3, 4},
            "application/vnd.microsoft.portable-executable");

        byte[] compound = new byte[]{
            (byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0,
            (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1, 0, 0, 0, 0
        };
        assertType("coordination.rvt", compound, "application/vnd.autodesk.revit");
    }

    @Test
    void rejectsKnownExtensionWhenThePayloadClearlyBelongsToAnotherType() throws Exception {
        byte[] workbook = zip(Map.of(
            "[Content_Types].xml", "types", "xl/workbook.xml", "workbook"
        ));

        assertThatThrownBy(() -> detect("pretends-to-be-word.docx", workbook))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("FIELD_UPLOAD_EXTENSION_MISMATCH"));
        assertThatThrownBy(() -> detect("archive.docx", zip(Map.of("readme.txt", "safe"))))
            .isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.getCode()).isEqualTo("FIELD_UPLOAD_EXTENSION_MISMATCH"));
    }

    private void assertType(String name, byte[] bytes, String expected) throws Exception {
        assertThat(detect(name, bytes).contentType()).isEqualTo(expected);
    }

    private FieldUploadDocumentTypeDetector.DetectedDocument detect(String name, byte[] bytes)
        throws Exception {
        return detector.detect(new ByteArrayInputStream(bytes), name, bytes.length);
    }

    private byte[] zip(Map<String, String> entries) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
