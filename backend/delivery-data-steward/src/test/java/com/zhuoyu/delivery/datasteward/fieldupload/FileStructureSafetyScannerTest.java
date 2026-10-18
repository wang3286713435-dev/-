package com.zhuoyu.delivery.datasteward.fieldupload;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class FileStructureSafetyScannerTest {

    @Test
    void acceptsAMinimalRealJpegFixture() throws Exception {
        byte[] jpeg = encodedImage("JPEG");

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(jpeg),
            "photo.jpg",
            "image/jpeg",
            (long) jpeg.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
    }

    @Test
    void acceptsAMinimalRealPngFixture() throws Exception {
        byte[] png = encodedImage("PNG");

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(png),
            "plan.png",
            "image/png",
            (long) png.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
    }

    @Test
    void acceptsAMinimalHeicIsoBaseMediaFixture() throws Exception {
        byte[] heic = minimalHeif("heic", "mif1");

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(heic),
            "iphone.heic",
            "image/heic",
            (long) heic.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
    }

    @Test
    void acceptsAMinimalPdfWithHeaderAndEndMarker() throws Exception {
        byte[] pdf = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF\n"
            .getBytes(StandardCharsets.US_ASCII);

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(pdf),
            "inspection.pdf",
            "application/pdf",
            (long) pdf.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
    }

    @Test
    void rejectsARealImageRenamedWithAFakeExtension() throws Exception {
        byte[] jpeg = encodedImage("JPEG");

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(jpeg),
            "photo.pdf",
            "image/jpeg",
            (long) jpeg.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_FILE_STRUCTURE_INVALID");
    }

    @Test
    void rejectsArbitraryBytesWithOnlyAJpegMagicPrefix() throws Exception {
        byte[] disguised = new byte[]{
            (byte) 0xff, (byte) 0xd8, (byte) 0xff, 'n', 'o', 't', '-', 'j', 'p', 'e', 'g'
        };

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(disguised),
            "disguised.jpg",
            "image/jpeg",
            (long) disguised.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_FILE_STRUCTURE_INVALID");
    }

    @Test
    void acceptsAMinimalHeifIsoBaseMediaFixture() throws Exception {
        byte[] heif = minimalHeif("mif1", "msf1");

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(heif),
            "camera.heif",
            "image/heif",
            (long) heif.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
    }

    @Test
    void rejectsAnHeicHeaderWithoutItsMetadataContainer() throws Exception {
        byte[] incomplete = ByteBuffer.allocate(24)
            .putInt(24)
            .put("ftyp".getBytes(StandardCharsets.US_ASCII))
            .put("heic".getBytes(StandardCharsets.US_ASCII))
            .putInt(0)
            .put("mif1".getBytes(StandardCharsets.US_ASCII))
            .put("heic".getBytes(StandardCharsets.US_ASCII))
            .array();

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(incomplete),
            "incomplete.heic",
            "image/heic",
            (long) incomplete.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
    }

    @Test
    void rejectsAJpegWhoseEncodedBodyIsTruncated() throws Exception {
        byte[] complete = encodedImage("JPEG");
        byte[] truncated = Arrays.copyOf(complete, complete.length - 2);

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(truncated),
            "truncated.jpg",
            "image/jpeg",
            (long) truncated.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
    }

    @Test
    void acceptsARealMinimalDocxContainer() throws Exception {
        byte[] docx = zipFixture(
            "[Content_Types].xml",
            "<Types><Override PartName=\"/word/document.xml\"/></Types>",
            "word/document.xml",
            "<w:document/>"
        );

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(docx),
            "项目周报.docx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            (long) docx.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.SAFE);
    }

    @Test
    void rejectsAnOfficeExtensionWhoseContainerBelongsToAnotherOfficeFamily() throws Exception {
        byte[] xlsx = zipFixture(
            "[Content_Types].xml",
            "<Types><Override PartName=\"/xl/workbook.xml\"/></Types>",
            "xl/workbook.xml",
            "<workbook/>"
        );

        FieldContentSafetyScanner.ScanResult result = new FileStructureSafetyScanner().scan(
            new ByteArrayInputStream(xlsx),
            "伪装周报.docx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            (long) xlsx.length
        );

        assertThat(result.decision()).isEqualTo(FieldContentSafetyScanner.Decision.REJECTED);
        assertThat(result.code()).isEqualTo("FIELD_UPLOAD_FILE_STRUCTURE_INVALID");
    }

    private byte[] encodedImage(String format) throws Exception {
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(image, format, output)).isTrue();
        return output.toByteArray();
    }

    private byte[] minimalHeif(String majorBrand, String compatibleBrand) {
        ByteBuffer bytes = ByteBuffer.allocate(36);
        bytes.putInt(24);
        bytes.put("ftyp".getBytes(StandardCharsets.US_ASCII));
        bytes.put(majorBrand.getBytes(StandardCharsets.US_ASCII));
        bytes.putInt(0);
        bytes.put(compatibleBrand.getBytes(StandardCharsets.US_ASCII));
        bytes.put(majorBrand.getBytes(StandardCharsets.US_ASCII));
        bytes.putInt(12);
        bytes.put("meta".getBytes(StandardCharsets.US_ASCII));
        bytes.putInt(0);
        return bytes.array();
    }

    private byte[] zipFixture(String... nameAndContent) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (int index = 0; index < nameAndContent.length; index += 2) {
                zip.putNextEntry(new ZipEntry(nameAndContent[index]));
                zip.write(nameAndContent[index + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
