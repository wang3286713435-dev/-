package com.zhuoyu.delivery.datasteward.fieldupload;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "delivery.mobile.upload")
public class FieldUploadScannerProperties {

    private boolean enabled;
    private String scannerMode = "STRUCTURAL";
    private boolean requireExternalScanner;
    private Path temporaryDirectory = Path.of(
        System.getProperty("java.io.tmpdir"),
        "delivery-field-upload-scans"
    );
    private ClamAv clamav = new ClamAv();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getScannerMode() {
        return scannerMode;
    }

    public void setScannerMode(String scannerMode) {
        this.scannerMode = scannerMode;
    }

    public boolean isRequireExternalScanner() {
        return requireExternalScanner;
    }

    public void setRequireExternalScanner(boolean requireExternalScanner) {
        this.requireExternalScanner = requireExternalScanner;
    }

    public Path getTemporaryDirectory() {
        return temporaryDirectory;
    }

    public void setTemporaryDirectory(Path temporaryDirectory) {
        this.temporaryDirectory = temporaryDirectory;
    }

    public ClamAv getClamav() {
        return clamav;
    }

    public void setClamav(ClamAv clamav) {
        this.clamav = clamav == null ? new ClamAv() : clamav;
    }

    public static class ClamAv {

        private boolean enabled;
        private String host = "127.0.0.1";
        private int port = 3310;
        private int connectTimeoutMillis = 5_000;
        private int readTimeoutMillis = 120_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public int getPort() {
            return port;
        }

        public void setPort(int port) {
            this.port = port;
        }

        public int getConnectTimeoutMillis() {
            return connectTimeoutMillis;
        }

        public void setConnectTimeoutMillis(int connectTimeoutMillis) {
            this.connectTimeoutMillis = connectTimeoutMillis;
        }

        public int getReadTimeoutMillis() {
            return readTimeoutMillis;
        }

        public void setReadTimeoutMillis(int readTimeoutMillis) {
            this.readTimeoutMillis = readTimeoutMillis;
        }
    }
}
