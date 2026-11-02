package com.zhuoyu.delivery.datasteward.nas.intake.content;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * NAS intake only: no mobile filename or structural allow-list. Full input is sent through
 * a qualified ClamAV INSTREAM scan, after an exact engine-version check. Qualification is operator
 * admission, not configuration self-discovery; a version match alone cannot prove coverage.
 * The deadline closes network sockets. The caller must supply a locally bounded replay
 * stream: closing a socket cannot interrupt an arbitrary blocking InputStream implementation.
 * Not a Spring component, so it cannot replace the existing mobile scanner bean.
 */
public final class NasIntakeClamAvScanner implements FieldContentSafetyScanner {
    private static final int MAX_RESPONSE_BYTES = 4096;
    private static final Pattern VERSION = Pattern.compile(
        "ClamAV ((?:0|[1-9][0-9]{0,8})\\.(?:0|[1-9][0-9]{0,8})\\.(?:0|[1-9][0-9]{0,8})"
            + "(?:-(?:beta|rc))?)/([1-9][0-9]{0,9})/"
            + "((?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) (?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) "
            + "(?: [1-9]|[1-9]|[12][0-9]|3[01]) (?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9] [1-9][0-9]{3})");
    private static final DateTimeFormatter VERSION_DATE = DateTimeFormatter
        .ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.US).withResolverStyle(ResolverStyle.STRICT);
    private static final Semaphore SLOTS = new Semaphore(4);
    private static final ScheduledThreadPoolExecutor DEADLINES = deadlines();
    private final Configuration configuration;
    private final Configuration attemptConfiguration;

    public NasIntakeClamAvScanner(NasIntakeScannerProperties properties) {
        configuration = Configuration.qualified(properties);
        attemptConfiguration=configuration==null?Configuration.bestEffort(properties):configuration;
    }

    /** Zero means this scanner cannot attest SAFE, independently of source integrity. */
    public long qualifiedMaxBytes() {
        return configuration == null ? 0 : configuration.maxBytes();
    }

    public long attemptMaxBytes(){return attemptConfiguration==null?0:attemptConfiguration.maxBytes();}

    public ScanResult scanBestEffort(InputStream input,String fileName,String contentType,Long sizeBytes) {
        if(configuration!=null)return scan(input,fileName,contentType,sizeBytes);
        var result=scanWithConfiguration(attemptConfiguration,input,sizeBytes);
        return result.decision()==Decision.SAFE?unavailable("NAS_INTAKE_SCANNER_NOT_QUALIFIED"):result;
    }

    @Override
    public ScanResult scan(InputStream input, String fileName, String contentType, Long sizeBytes) {
        return scanWithConfiguration(configuration,input,sizeBytes);
    }

    private ScanResult scanWithConfiguration(Configuration config,InputStream input,Long sizeBytes) {
        if (config == null) return unavailable("NAS_INTAKE_SCANNER_NOT_QUALIFIED");
        if (input == null || sizeBytes == null || sizeBytes < 0) return sizeMismatch();
        if (sizeBytes > config.maxBytes()) return ScanResult.coverageExceeded();
        if (!SLOTS.tryAcquire()) return unavailable("NAS_INTAKE_SCANNER_BUSY");
        try (Deadline deadline = new Deadline(config.totalTimeoutMillis())) {
            try {
                try (Socket socket = connect(config, deadline)) {
                    socket.getOutputStream().write("zVERSION\0".getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                    String actual=engineVersion(response(socket.getInputStream()));
                    if(actual==null || config.engineVersion()!=null && !config.engineVersion().equals(actual)) {
                        return unavailable("NAS_INTAKE_SCANNER_VERSION_MISMATCH");
                    }
                    deadline.check();
                }
                try (Socket socket = connect(config, deadline)) {
                    DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                    output.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
                    byte[] bytes = new byte[64 * 1024];
                    long count = 0;
                    while (count < sizeBytes) {
                        deadline.check();
                        int read = input.read(bytes, 0, (int) Math.min(bytes.length, sizeBytes - count));
                        if (read < 0) return sizeMismatch();
                        if (read == 0) {
                            int value = input.read();
                            if (value < 0) return sizeMismatch();
                            bytes[0] = (byte) value;
                            read = 1;
                        }
                        deadline.check();
                        output.writeInt(read);
                        output.write(bytes, 0, read);
                        count += read;
                    }
                    if (input.read() != -1) return sizeMismatch();
                    deadline.check();
                    output.writeInt(0);
                    output.flush();
                    String reply = response(socket.getInputStream());
                    deadline.check();
                    return classify(reply);
                }
            } catch (IOException failure) {
                return unavailable(deadline.expired()
                    ? "NAS_INTAKE_SCANNER_TIMEOUT" : "NAS_INTAKE_SCANNER_UNAVAILABLE");
            }
        } finally {
            SLOTS.release();
        }
    }

    private static Socket connect(Configuration config, Deadline deadline) throws IOException {
        Socket socket = new Socket();
        deadline.attach(socket);
        socket.connect(new InetSocketAddress(config.address(), config.port()),
            Math.min(config.connectTimeoutMillis(), deadline.remainingMillis()));
        socket.setSoTimeout(Math.min(config.readTimeoutMillis(), deadline.remainingMillis()));
        return socket;
    }

    private static String response(InputStream input) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        while (result.size() < MAX_RESPONSE_BYTES) {
            int value = input.read();
            if (value == 0) return result.toString(StandardCharsets.US_ASCII);
            if (value < 32 || value > 126) throw new IOException("INVALID_CLAMD_RESPONSE");
            result.write(value);
        }
        throw new IOException("CLAMD_RESPONSE_LIMIT");
    }

    private static ScanResult classify(String response) {
        String normalized = response.toUpperCase(Locale.ROOT);
        if (normalized.matches("^STREAM: HEURISTICS\\.LIMITS\\.EXCEEDED(?:\\.[A-Z0-9_]+)* FOUND$")
            || normalized.matches("^INSTREAM SIZE LIMIT EXCEEDED\\.? ERROR$")) {
            return ScanResult.coverageExceeded();
        }
        if (normalized.matches("^STREAM: HEURISTICS\\.ENCRYPTED(?:\\.[A-Z0-9_]+)* FOUND$")) {
            return new ScanResult(Decision.UNAVAILABLE, "NAS_INTAKE_CONTENT_ENCRYPTED",
                "文件已加密，无法完成内容检查");
        }
        if (normalized.matches("^STREAM: .+ FOUND$")) {
            return ScanResult.rejected("FIELD_UPLOAD_MALWARE_DETECTED", "文件未通过恶意内容检查");
        }
        if ("STREAM: OK".equals(normalized)) return ScanResult.safe();
        return unavailable("NAS_INTAKE_SCANNER_UNAVAILABLE");
    }

    private static ScanResult sizeMismatch() {
        return ScanResult.rejected("FIELD_UPLOAD_SIZE_MISMATCH", "源文件正文大小与声明值不一致");
    }

    private static ScanResult unavailable(String code) {
        return new ScanResult(Decision.UNAVAILABLE, code, "项目文件安全检查服务尚未就绪，暂不可发布");
    }

    private static ScheduledThreadPoolExecutor deadlines() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "nas-intake-scan-deadline");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /** Parse the full daemon response; only the exact engine token is the compatibility pin. */
    private static String engineVersion(String response) {
        if (response == null || response.length() > 200) return null;
        var match = VERSION.matcher(response);
        if (!match.matches()) return null;
        try {
            if (Long.parseLong(match.group(2)) > 0xffff_ffffL) return null;
            // ClamAV emits ctime with a space-padded day; accept its unpadded equivalent too.
            LocalDateTime.parse(match.group(3).replace("  ", " "), VERSION_DATE);
            return match.group(1);
        } catch (DateTimeParseException | NumberFormatException malformed) {
            return null;
        }
    }

    private record Configuration(InetAddress address, int port, String engineVersion, long maxBytes,
                                 int connectTimeoutMillis, int readTimeoutMillis, int totalTimeoutMillis) {
        static Configuration bestEffort(NasIntakeScannerProperties properties) {
            if(properties==null || properties.getPort()<1 || properties.getPort()>65535
                || properties.getConnectTimeoutMillis()<1 || properties.getReadTimeoutMillis()<1
                || properties.getTotalTimeoutMillis()<1 || properties.getTotalTimeoutMillis()>600000)return null;
            try {
                String host=properties.getHost();
                if(host==null || !(host.matches("[0-9]+(?:\\.[0-9]{1,3}){3}")
                    || host.contains(":") && host.matches("[0-9a-fA-F:.]+")))return null;
                long bound=100L*1024*1024;
                if(properties.getMaxInputBytes()>0)bound=Math.min(bound,properties.getMaxInputBytes());
                return new Configuration(InetAddress.getByName(host),properties.getPort(),null,bound,
                    properties.getConnectTimeoutMillis(),properties.getReadTimeoutMillis(),properties.getTotalTimeoutMillis());
            } catch(IOException invalid){return null;}
        }
        static Configuration qualified(NasIntakeScannerProperties properties) {
            if (properties == null || !properties.isQualified()
                || properties.getQualificationReportSha256() == null
                || !properties.getQualificationReportSha256().matches("[0-9a-f]{64}")
                || !properties.isAlertExceedsMaxQualified() || properties.getMaxInputBytes() <= 0
                || properties.getQualifiedStreamMaxBytes() < properties.getMaxInputBytes()
                || properties.getQualifiedFileMaxBytes() < properties.getMaxInputBytes()
                || properties.getQualifiedScanMaxBytes() < properties.getMaxInputBytes()
                || properties.getPort() < 1 || properties.getPort() > 65535
                || properties.getConnectTimeoutMillis() < 1 || properties.getReadTimeoutMillis() < 1
                || properties.getTotalTimeoutMillis() < 1 || properties.getTotalTimeoutMillis() > 600000) return null;
            try {
                String engine = NasIntakeClamAvScanner.engineVersion(properties.getQualifiedDaemonVersion());
                if (engine == null) return null;
                String host = properties.getHost();
                // Numerical literals prevent unbounded DNS resolution outside the socket deadline.
                if (host == null || !(host.matches("[0-9]+(?:\\.[0-9]+){3}")
                    || (host.contains(":") && host.matches("[0-9a-fA-F:.]+")))) return null;
                InetAddress address = InetAddress.getByName(host);
                return new Configuration(address, properties.getPort(), engine,
                    properties.getMaxInputBytes(), properties.getConnectTimeoutMillis(),
                    properties.getReadTimeoutMillis(), properties.getTotalTimeoutMillis());
            } catch (IOException invalidAddress) { return null; }
        }
    }

    private static final class Deadline implements AutoCloseable {
        private final long end;
        private final ScheduledFuture<?> timer;
        private Socket socket;
        private volatile boolean expired;
        private boolean closed;

        Deadline(int milliseconds) {
            end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds);
            timer = DEADLINES.schedule(this::expire, milliseconds, TimeUnit.MILLISECONDS);
        }
        synchronized void attach(Socket next) throws IOException {
            if (closed || expired()) { next.close(); throw new IOException("SCAN_DEADLINE"); }
            socket = next;
        }
        void check() throws IOException {
            if (expired()) throw new IOException("SCAN_DEADLINE");
        }
        int remainingMillis() throws IOException {
            check();
            return (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()));
        }
        boolean expired() { return expired || System.nanoTime() - end >= 0; }
        private synchronized void expire() {
            expired = true;
            closeSocket();
        }
        private void closeSocket() {
            if (socket != null) try { socket.close(); } catch (IOException ignored) { }
        }
        @Override public synchronized void close() {
            closed = true;
            timer.cancel(false);
            closeSocket();
        }
    }
}
