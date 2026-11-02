package com.zhuoyu.delivery.datasteward.nas.intake.content;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NasProjectContentTypeDetectorTest {
    private final NasProjectContentTypeDetector detector = new NasProjectContentTypeDetector();
    @TempDir Path temporary;
    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static byte[] hex(String value) { return HexFormat.of().parseHex(value.replace(" ", "")); }
    private NasProjectContentTypeDetector.DetectedContent detect(byte[] bytes) throws IOException {
        return detector.detect(new ByteArrayInputStream(bytes), bytes.length);
    }
    private void type(byte[] bytes, String mime, boolean archiveOnly) throws IOException {
        var result = detect(bytes);
        assertEquals(mime, result.contentType()); assertEquals(bytes.length == 0, result.empty());
        assertEquals(archiveOnly, result.archiveOnly());
    }

    @Test void emptyAndOneByteFilesRemainValidIntakeCandidates() throws Exception {
        type(new byte[0], "application/octet-stream", false);
        type(utf8("A"), "text/plain", false);
        type(utf8("\n"), "text/plain", false);
        type(new byte[] {0}, "application/octet-stream", true);
        type(new byte[] {(byte)255}, "application/octet-stream", true);
    }

    @Test void recognizesUtf8TextWithoutDeclaringItSafeOrChangingTheInput() throws Exception {
        byte[] input = utf8("\ufeff项目资料 😀\n普通内容\t第二行\r\n");
        byte[] saved = input.clone();
        type(input, "text/plain", false);
        assertArrayEquals(saved, input);
        assertFalse(detect(utf8("\ufeff")).empty(), "a BOM-only file still has bytes");
    }

    @Test void invalidAndBinaryUtf8DoesNotBecomeText() throws Exception {
        for (byte[] bytes : List.of(hex("c0 af"), hex("ed a0 80"), hex("e4 b8"), hex("ff fe 41 00"), utf8("text\u0000more"), hex("01 02 03"))) {
            type(bytes, "application/octet-stream", true);
        }
    }

    @Test void recognizesBoundedMagicWithoutParsingContainersOrValidatingTheDocument() throws Exception {
        var samples = new LinkedHashMap<String,String>();
        samples.put("255044462d312e37", "application/pdf");
        samples.put("89504e470d0a1a0a", "image/png");
        samples.put("ffd8ffe000104a464946", "image/jpeg");
        samples.put("474946383961", "image/gif");
        samples.put("474946383761", "image/gif");
        samples.put("524946461000000057454250", "image/webp");
        samples.put("49492a00", "image/tiff");
        samples.put("4d4d002a", "image/tiff");
        for (var sample : samples.entrySet()) type(hex(sample.getKey()), sample.getValue(), false);
        for (byte[] zip : List.of(hex("504b0304"), hex("504b0506"), hex("504b0708"))) type(zip, "application/zip", true);
        type(utf8("SQLite format 3\u0000"), "application/vnd.sqlite3", true);
        type(hex("1f8b08"), "application/gzip", true);
        type(hex("377abcaf271c"), "application/x-7z-compressed", true);
        type(hex("526172211a0700"), "application/vnd.rar", true);
        type(hex("526172211a070100"), "application/vnd.rar", true);
    }

    @Test void actualNamesCannotCreateAnExtensionAllowlistOrOverrideObservedMagic() throws Exception {
        record Example(String name, byte[] bytes, String mime, boolean archiveOnly) { }
        var examples = List.of(
            new Example("renamed.pdf", hex("89504e470d0a1a0a"), "image/png", false),
            new Example("renamed.jpg", utf8("%PDF-1.7"), "application/pdf", false),
            new Example("README", utf8("普通说明"), "text/plain", false),
            new Example("no-extension", hex("89504e470d0a1a0a"), "image/png", false),
            new Example("ordinary.bak", utf8("SQLite format 3\u0000"), "application/vnd.sqlite3", true),
            new Example("business.db", utf8("plain text despite the suffix"), "text/plain", false),
            new Example("geometry.osgb", hex("00000000ffff0102"), "application/octet-stream", true),
            new Example("unknown.ztest", hex("00ff120045"), "application/octet-stream", true));
        for (var example : examples) {
            Path file = temporary.resolve(example.name()); Files.write(file, example.bytes());
            try (InputStream input = Files.newInputStream(file)) {
                var result = detector.detect(input, Files.size(file));
                assertEquals(example.mime(), result.contentType(), example.name());
                assertEquals(example.archiveOnly(), result.archiveOnly(), example.name());
            }
        }
    }

    @Test void textPrefixEndingInsideOneUtf8CharacterIsNotMisclassifiedAsBinary() throws Exception {
        for (String suffix : List.of("中", "😀")) {
            int start = NasProjectContentTypeDetector.MAX_PREFIX_BYTES - 1;
            byte[] bytes = utf8("a".repeat(start) + suffix);
            try (var input = new ByteArrayInputStream(bytes)) {
                var result = detector.detect(input, bytes.length);
                assertEquals("text/plain", result.contentType());
                assertEquals(bytes.length - NasProjectContentTypeDetector.MAX_PREFIX_BYTES, input.available());
            }
            byte[] incompleteAtEof = Arrays.copyOf(bytes, NasProjectContentTypeDetector.MAX_PREFIX_BYTES);
            type(incompleteAtEof, "application/octet-stream", true);
        }
        byte[] invalidWithinPrefix = utf8("a".repeat(NasProjectContentTypeDetector.MAX_PREFIX_BYTES - 2));
        invalidWithinPrefix = Arrays.copyOf(invalidWithinPrefix, NasProjectContentTypeDetector.MAX_PREFIX_BYTES);
        invalidWithinPrefix[invalidWithinPrefix.length-2] = (byte)0xe4;
        invalidWithinPrefix[invalidWithinPrefix.length-1] = 0x41;
        assertEquals("application/octet-stream", detector.detectPrefix(invalidWithinPrefix, Long.MAX_VALUE).contentType());
    }

    @Test void streamReadsOnlyOneBoundedPrefixAndNeverClosesOrUnpacksZip() throws Exception {
        var source = new BudgetInput(hex("504b0304"));
        var result = detector.detect(source, Long.MAX_VALUE);
        assertEquals("application/zip", result.contentType());
        assertTrue(result.archiveOnly());
        assertEquals(NasProjectContentTypeDetector.MAX_PREFIX_BYTES, source.position);
        assertFalse(source.closed);
        assertFalse(detector.detectPrefix(utf8("plain"), 5).archiveOnly());
    }

    @Test void detectsSmallSourceSizeMismatchesWithoutReadingTheWholeLargeSource() {
        assertThrows(IllegalArgumentException.class, () -> detector.detect(new BudgetInput(new byte[0]), -1));
        for (long declared : new long[] {0, 1, 4}) {
            assertThrows(IOException.class, () -> detector.detect(new ByteArrayInputStream(new byte[] {1,2,3}), declared));
        }
        assertThrows(IOException.class, () -> detector.detect(new ByteArrayInputStream(new byte[10]), 10000));
        assertThrows(IllegalArgumentException.class, () -> detector.detectPrefix(new byte[8193], 10000));
        assertThrows(IllegalArgumentException.class, () -> detector.detectPrefix(new byte[1], 10000));
        assertThrows(IllegalArgumentException.class, () -> detector.detectPrefix(new byte[1], 0));
        assertThrows(IllegalArgumentException.class, () -> detector.detectPrefix(new byte[0], -1));
    }

    @Test void smallTextUsesOneEofProbeAndDoesNotCloseCallerStream() throws Exception {
        var source = new ByteArrayInputStream(utf8("文字")) {
            boolean closed;
            @Override public void close() { closed = true; }
        };
        assertEquals("text/plain", detector.detect(source, 6).contentType());
        assertEquals(-1, source.read());
        assertFalse(source.closed);
    }

    @Test void executableMagicAndShebangRequireArchiveOnlyButDoNotRejectIntake() throws Exception {
        type(hex("7f454c4602010100"), "application/x-elf", true);
        type(hex("4d5a900003000000"), "application/x-dosexec", true);
        for (byte[] magic : List.of(hex("feedface"),hex("cefaedfe"),hex("feedfacf"),hex("cffaedfe"))) {
            type(magic, "application/x-mach-binary", true);
        }
        type(utf8("#!/usr/bin/env python3\nprint('hello')\n"), "text/plain", true);
        type(utf8("\ufeff#!/bin/sh\necho hello\n"), "text/plain", true);
    }

    @Test void reliableActiveMarkupNeverReceivesExecutableMime() throws Exception {
        for (String value : List.of("<!DOCTYPE html><html><body>test</body></html>",
            " \ufeff<svg xmlns='http://www.w3.org/2000/svg'><script>test</script></svg>",
            "<!-- header --><HTML>test</HTML>", "<?xml version='1.0'?><svg />", "<script>alert(1)</script>")) {
            type(utf8(value), "text/plain", true);
        }
        type(utf8("Example text explaining <html> syntax"), "text/plain", false);
        // Script text without a reliable signature is still plain text, never JavaScript MIME.
        type(utf8("alert(1);"), "text/plain", false);
    }

    private static final class BudgetInput extends InputStream {
        final byte[] header; int position; boolean closed;
        BudgetInput(byte[] header) { this.header=header; }
        @Override public int read() {
            if (position >= NasProjectContentTypeDetector.MAX_PREFIX_BYTES) throw new AssertionError("read past prefix budget");
            return position < header.length ? header[position++] & 255 : next();
        }
        private int next() { position++; return 0; }
        @Override public int read(byte[] bytes, int offset, int length) {
            if (length == 0) return 0;
            int count = Math.min(length, NasProjectContentTypeDetector.MAX_PREFIX_BYTES - position);
            if (count == 0) throw new AssertionError("read past prefix budget");
            for (int i=0;i<count;i++) bytes[offset+i]=(byte)read();
            return count;
        }
        @Override public void close() { closed=true; }
    }
}
