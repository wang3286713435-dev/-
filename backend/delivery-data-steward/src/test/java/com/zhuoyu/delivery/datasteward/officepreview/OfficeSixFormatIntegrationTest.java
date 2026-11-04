package com.zhuoyu.delivery.datasteward.officepreview;

import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="OFFICE_TEST_EXECUTABLE", matches=".+")
class OfficeSixFormatIntegrationTest {
    @TempDir Path temp;
    @Test void sixRealFormatsProduceReadablePdf() throws Exception {
        Path executable = Path.of(System.getenv("OFFICE_TEST_EXECUTABLE"));
        try (var doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("Office fixture 中文预览 Word 123");
            var table = doc.createTable(2, 2); table.getRow(0).getCell(0).setText("项目");
            table.getRow(1).getCell(0).setText("TEST-001");
            try (var out = Files.newOutputStream(temp.resolve("sample.docx"))) { doc.write(out); }
        }
        try (var book = new XSSFWorkbook()) {
            for (String name : List.of("第一表", "第二表")) {
                var sheet = book.createSheet(name);
                sheet.createRow(0).createCell(0).setCellValue("Office fixture 中文预览 Excel 123");
                sheet.createRow(1).createCell(0).setCellValue(40);
                sheet.getRow(1).createCell(1).setCellValue(2);
                sheet.getRow(1).createCell(2).setCellFormula("A2+B2");
                sheet.setColumnWidth(0, 15000); sheet.getPrintSetup().setLandscape(true);
            }
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            try (var out = Files.newOutputStream(temp.resolve("sample.xlsx"))) { book.write(out); }
        }
        try (var slides = new XMLSlideShow()) {
            for (int i=1;i<=2;i++) {
                var text = slides.createSlide().createTextBox();
                text.setAnchor(new java.awt.Rectangle(30, 30, 600, 200));
                text.setText("Office fixture 中文预览 PowerPoint 123 page " + i);
            }
            try (var out = Files.newOutputStream(temp.resolve("sample.pptx"))) { slides.write(out); }
        }
        // Export generated sources to genuine legacy binary formats, never rename extensions.
        for (String[] format : List.of(new String[]{"docx", "doc:MS Word 97"},
            new String[]{"xlsx", "xls:MS Excel 97"}, new String[]{"pptx", "ppt:MS PowerPoint 97"})) {
            Process export = new ProcessBuilder(executable.toString(), "-env:UserInstallation=" + temp.resolve("fixture-profile").toUri(),
                "--headless", "--convert-to", format[1], "--outdir", temp.toString(), temp.resolve("sample."+format[0]).toString())
                .redirectErrorStream(true).redirectOutput(temp.resolve("fixture-export.log").toFile()).start();
            try {
                assertThat(export.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)).as("legacy fixture export " + format[0]).isTrue();
                assertThat(export.exitValue()).isZero();
            } finally {
                export.descendants().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                if (export.isAlive()) { export.destroyForcibly(); export.waitFor(2, java.util.concurrent.TimeUnit.SECONDS); }
            }
        }
        var converter = new BoundedOfficeConverter(executable, temp.resolve("jobs"),
            new BoundedOfficeConverter.Limits(10_000_000, 20_000_000, 100_000_000, Duration.ofSeconds(40)));
        Path evidence = System.getenv("OFFICE_TEST_EVIDENCE") == null ? null : Path.of(System.getenv("OFFICE_TEST_EVIDENCE"));
        if (evidence != null) Files.createDirectories(evidence);
        for (String extension : List.of("doc", "docx", "xls", "xlsx", "ppt", "pptx")) {
            byte[] source = Files.readAllBytes(temp.resolve("sample." + extension));
            if (evidence != null) Files.write(evidence.resolve("sample."+extension), source);
            var result = converter.convert(new OfficePreviewSource(1, 2, 3, OfficePreviewSource.digest(source), source.length, extension),
                new java.io.ByteArrayInputStream(source), () -> {});
            try (var document = Loader.loadPDF(result.bytes())) {
                assertThat(new PDFTextStripper().getText(document)).contains("Office fixture", "123", "中文预览");
                assertThat(document.getNumberOfPages()).isGreaterThanOrEqualTo(extension.startsWith("doc") ? 1 : 2);
            }
            if (evidence != null) {
                Files.write(evidence.resolve("sample."+extension), source);
                Files.write(evidence.resolve(extension+".pdf"), result.bytes());
                Files.writeString(evidence.resolve(extension+".txt"), "sha256="+result.checksum()+"\npages="+result.pages()+"\n");
            }
        }
    }
}
