package com.zhuoyu.delivery.datasteward.fieldupload;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

public final class FileStructureSafetyScanner implements FieldContentSafetyScanner {

    private static final long MAX_IMAGE_PIXELS = 100_000_000L;
    private static final Set<String> HEIC_BRANDS = Set.of("heic", "heix", "hevc", "hevx");
    private static final Set<String> HEIF_BRANDS = Set.of("mif1", "msf1");

    @Override
    public ScanResult scan(InputStream input, String fileName, String contentType, Long sizeBytes) {
        String normalizedType = contentType == null ? "" : contentType.trim().toLowerCase(Locale.ROOT);
        if ("image/jpeg".equals(normalizedType) && hasExtension(fileName, ".jpg", ".jpeg")) {
            return validateImage(input, "JPEG", sizeBytes);
        }
        if ("image/png".equals(normalizedType) && hasExtension(fileName, ".png")) {
            return validateImage(input, "PNG", sizeBytes);
        }
        if ("image/heic".equals(normalizedType) && hasExtension(fileName, ".heic")) {
            return validateHeif(input, sizeBytes, HEIC_BRANDS);
        }
        if ("image/heif".equals(normalizedType) && hasExtension(fileName, ".heif")) {
            return validateHeif(input, sizeBytes, HEIF_BRANDS);
        }
        if ("application/pdf".equals(normalizedType) && hasExtension(fileName, ".pdf")) {
            return validatePdf(input, sizeBytes);
        }
        if (isDocumentType(normalizedType)) {
            return validateDocument(input, fileName, normalizedType, sizeBytes);
        }
        return invalidStructure();
    }

    private boolean isDocumentType(String contentType) {
        return contentType.startsWith("application/") || "text/plain".equals(contentType)
            || "image/vnd.dwg".equals(contentType);
    }

    private ScanResult validateDocument(
        InputStream input,
        String fileName,
        String expectedContentType,
        Long sizeBytes
    ) {
        if (sizeBytes == null || sizeBytes <= 0) {
            return invalidStructure();
        }
        try {
            FieldUploadDocumentTypeDetector.DetectedDocument detected =
                new FieldUploadDocumentTypeDetector().detect(input, fileName, sizeBytes);
            return expectedContentType.equals(detected.contentType())
                ? ScanResult.safe()
                : invalidStructure();
        } catch (IOException | RuntimeException exception) {
            return invalidStructure();
        }
    }

    private ScanResult validateImage(InputStream input, String expectedFormat, Long sizeBytes) {
        try (ImageInputStream imageInput = ImageIO.createImageInputStream(input)) {
            if (imageInput == null || !hasRequiredImageTrailer(imageInput, expectedFormat, sizeBytes)) {
                return invalidStructure();
            }
            imageInput.seek(0);
            Iterator<ImageReader> readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) {
                return invalidStructure();
            }
            ImageReader reader = readers.next();
            try {
                if (!expectedFormat.equalsIgnoreCase(reader.getFormatName())) {
                    return invalidStructure();
                }
                reader.setInput(imageInput, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_IMAGE_PIXELS) {
                    return invalidStructure();
                }
                if (reader.read(0) == null) {
                    return invalidStructure();
                }
                return ScanResult.safe();
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException exception) {
            return invalidStructure();
        }
    }

    private boolean hasRequiredImageTrailer(
        ImageInputStream input,
        String expectedFormat,
        Long sizeBytes
    ) throws IOException {
        if (sizeBytes == null) {
            return false;
        }
        if ("JPEG".equalsIgnoreCase(expectedFormat)) {
            if (sizeBytes < 4) {
                return false;
            }
            input.seek(sizeBytes - 2);
            return input.readUnsignedByte() == 0xff && input.readUnsignedByte() == 0xd9;
        }
        if ("PNG".equalsIgnoreCase(expectedFormat)) {
            byte[] iend = new byte[]{
                0, 0, 0, 0, 'I', 'E', 'N', 'D',
                (byte) 0xae, 0x42, 0x60, (byte) 0x82
            };
            if (sizeBytes < iend.length) {
                return false;
            }
            input.seek(sizeBytes - iend.length);
            byte[] actual = new byte[iend.length];
            input.readFully(actual);
            return Arrays.equals(actual, iend);
        }
        return false;
    }

    private boolean hasExtension(String fileName, String... accepted) {
        String normalized = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        for (String extension : accepted) {
            if (normalized.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    private ScanResult validateHeif(InputStream input, Long sizeBytes, Set<String> expectedBrands) {
        try {
            return validHeifContainer(input, sizeBytes, expectedBrands)
                ? ScanResult.safe()
                : invalidStructure();
        } catch (IOException | RuntimeException exception) {
            return invalidStructure();
        }
    }

    private boolean validHeifContainer(
        InputStream input,
        Long sizeBytes,
        Set<String> expectedBrands
    ) throws IOException {
        if (sizeBytes == null || sizeBytes < 20) {
            return false;
        }
        DataInputStream data = new DataInputStream(input);
        long remaining = sizeBytes;
        boolean firstBox = true;
        boolean foundExpectedBrand = false;
        boolean foundMetadata = false;
        while (remaining > 0) {
            if (remaining < 8) {
                return false;
            }
            long boxSize = Integer.toUnsignedLong(data.readInt());
            byte[] typeBytes = new byte[4];
            data.readFully(typeBytes);
            String boxType = new String(typeBytes, StandardCharsets.US_ASCII);
            long headerSize = 8;
            if (boxSize == 1) {
                if (remaining < 16) {
                    return false;
                }
                boxSize = data.readLong();
                headerSize = 16;
            } else if (boxSize == 0) {
                boxSize = remaining;
            }
            if (boxSize < headerSize || boxSize > remaining || (firstBox && !"ftyp".equals(boxType))) {
                return false;
            }
            long payloadSize = boxSize - headerSize;
            if ("ftyp".equals(boxType)) {
                if (payloadSize < 8 || (payloadSize - 8) % 4 != 0) {
                    return false;
                }
                foundExpectedBrand |= expectedBrands.contains(readFourCc(data));
                data.readInt();
                long compatibilityBytes = payloadSize - 8;
                while (compatibilityBytes > 0) {
                    foundExpectedBrand |= expectedBrands.contains(readFourCc(data));
                    compatibilityBytes -= 4;
                }
            } else {
                if ("meta".equals(boxType)) {
                    if (payloadSize < 4) {
                        return false;
                    }
                    foundMetadata = true;
                }
                data.skipNBytes(payloadSize);
            }
            remaining -= boxSize;
            firstBox = false;
        }
        return foundExpectedBrand && foundMetadata && input.read() == -1;
    }

    private String readFourCc(DataInputStream data) throws IOException {
        byte[] value = new byte[4];
        data.readFully(value);
        return new String(value, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
    }

    private ScanResult validatePdf(InputStream input, Long sizeBytes) {
        if (sizeBytes == null || sizeBytes < 14) {
            return invalidStructure();
        }
        try {
            byte[] prefix = input.readNBytes(8);
            if (prefix.length < 8
                || prefix[0] != '%' || prefix[1] != 'P' || prefix[2] != 'D'
                || prefix[3] != 'F' || prefix[4] != '-'
                || prefix[5] < '1' || prefix[5] > '2'
                || prefix[6] != '.'
                || prefix[7] < '0' || prefix[7] > '9') {
                return invalidStructure();
            }
            byte[] tail = prefix;
            byte[] buffer = new byte[8 * 1024];
            long actualSize = prefix.length;
            int read;
            while ((read = input.read(buffer)) != -1) {
                actualSize += read;
                tail = retainedTail(tail, buffer, read, 1024);
            }
            if (actualSize != sizeBytes
                || !contains(tail, "%%EOF".getBytes(StandardCharsets.US_ASCII))) {
                return invalidStructure();
            }
            return ScanResult.safe();
        } catch (IOException | RuntimeException exception) {
            return invalidStructure();
        }
    }

    private byte[] retainedTail(byte[] existing, byte[] next, int nextLength, int maximum) {
        int retainedExisting = Math.min(existing.length, Math.max(0, maximum - nextLength));
        int retainedNext = Math.min(nextLength, maximum);
        byte[] result = new byte[retainedExisting + retainedNext];
        System.arraycopy(
            existing,
            existing.length - retainedExisting,
            result,
            0,
            retainedExisting
        );
        System.arraycopy(
            next,
            nextLength - retainedNext,
            result,
            retainedExisting,
            retainedNext
        );
        return result;
    }

    private boolean contains(byte[] source, byte[] pattern) {
        if (source.length < pattern.length) {
            return false;
        }
        for (int index = 0; index <= source.length - pattern.length; index++) {
            if (Arrays.equals(
                source,
                index,
                index + pattern.length,
                pattern,
                0,
                pattern.length
            )) {
                return true;
            }
        }
        return false;
    }

    private ScanResult invalidStructure() {
        return ScanResult.rejected(
            "FIELD_UPLOAD_FILE_STRUCTURE_INVALID",
            "文件结构、扩展名或声明类型不一致，上传已拒绝"
        );
    }
}
