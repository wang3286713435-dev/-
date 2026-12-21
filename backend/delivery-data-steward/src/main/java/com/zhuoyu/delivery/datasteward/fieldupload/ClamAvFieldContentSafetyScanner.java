package com.zhuoyu.delivery.datasteward.fieldupload;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class ClamAvFieldContentSafetyScanner implements FieldContentSafetyScanner {

    private static final byte[] INSTREAM_COMMAND = "zINSTREAM\0".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_RESPONSE_BYTES = 4 * 1024;

    private final String host;
    private final int port;
    private final int connectTimeoutMillis;
    private final int readTimeoutMillis;

    public ClamAvFieldContentSafetyScanner(
        String host,
        int port,
        int connectTimeoutMillis,
        int readTimeoutMillis
    ) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("ClamAV host must not be blank");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("ClamAV port is outside 1..65535");
        }
        if (connectTimeoutMillis < 1 || readTimeoutMillis < 1) {
            throw new IllegalArgumentException("ClamAV timeouts must be positive");
        }
        this.host = host.trim();
        this.port = port;
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
    }

    @Override
    public ScanResult scan(InputStream input, String fileName, String contentType, Long sizeBytes) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMillis);
            socket.setSoTimeout(readTimeoutMillis);
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            output.write(INSTREAM_COMMAND);
            byte[] buffer = new byte[64 * 1024];
            long streamedBytes = 0;
            int read;
            try {
                while ((read = input.read(buffer)) != -1) {
                    streamedBytes += read;
                    output.writeInt(read);
                    output.write(buffer, 0, read);
                }
                output.writeInt(0);
                output.flush();
            } catch (IOException writeFailure) {
                try {
                    ClamAvResponse earlyResponse = readResponse(socket.getInputStream());
                    if (earlyResponse.nullTerminated()) {
                        return parseResponse(earlyResponse);
                    }
                } catch (IOException ignored) {
                    // Fall through to scannerUnavailable if no complete response arrived before close.
                }
                return scannerUnavailable("恶意内容检查服务暂不可用，上传已安全中止");
            }
            if (sizeBytes == null || streamedBytes != sizeBytes) {
                return ScanResult.rejected(
                    "FIELD_UPLOAD_SIZE_MISMATCH",
                    "上传正文大小与声明值不一致"
                );
            }

            ClamAvResponse response = readResponse(socket.getInputStream());
            return parseResponse(response);
        } catch (IOException exception) {
            return scannerUnavailable("恶意内容检查服务暂不可用，上传已安全中止");
        }
    }

    private ScanResult parseResponse(ClamAvResponse response) {
        if (!response.nullTerminated()) {
            return scannerUnavailable("恶意内容检查服务返回不完整，上传已安全中止");
        }
        String normalized = response.value().trim().toUpperCase(Locale.ROOT);
        if (normalized.matches("^STREAM: HEURISTICS\\.LIMITS\\.EXCEEDED(?:\\.[A-Z0-9_]+)* FOUND$")
            || normalized.matches("^INSTREAM SIZE LIMIT EXCEEDED\\.? ERROR$")) {
            return ScanResult.coverageExceeded();
        }
        if (normalized.matches("^STREAM: .+ FOUND$")) {
            return ScanResult.rejected(
                "FIELD_UPLOAD_MALWARE_DETECTED",
                "文件未通过恶意内容检查"
            );
        }
        if ("STREAM: OK".equals(normalized)) {
            return ScanResult.safe();
        }
        return scannerUnavailable("恶意内容检查服务返回异常，上传已安全中止");
    }

    private ClamAvResponse readResponse(InputStream input) throws IOException {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        while (response.size() <= MAX_RESPONSE_BYTES) {
            int value = input.read();
            if (value == 0) {
                return new ClamAvResponse(
                    response.toString(StandardCharsets.US_ASCII),
                    true
                );
            }
            if (value == -1) {
                return new ClamAvResponse(
                    response.toString(StandardCharsets.US_ASCII),
                    false
                );
            }
            response.write(value);
        }
        return new ClamAvResponse("", false);
    }

    private ScanResult scannerUnavailable(String message) {
        return ScanResult.unavailable(message);
    }

    private record ClamAvResponse(String value, boolean nullTerminated) {
    }
}
