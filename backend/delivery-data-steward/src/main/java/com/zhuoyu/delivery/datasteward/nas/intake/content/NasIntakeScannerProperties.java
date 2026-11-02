package com.zhuoyu.delivery.datasteward.nas.intake.content;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Operator admission of a dedicated daemon after an isolated full-content qualification.
 * These settings do not discover or prove the daemon's effective configuration. The report
 * must bind the deployed endpoint, daemon/config identities, limits and boundary evidence.
 */
@Component
@ConfigurationProperties(prefix = "delivery.storage.nas-intake.scanner")
public class NasIntakeScannerProperties {
    private boolean qualified;
    private String qualificationReportSha256 = "";
    // Full observed VERSION baseline. Runtime requires the same exact engine token,
    // while valid signature database serial/date updates are allowed.
    private String qualifiedDaemonVersion = "";
    private long maxInputBytes;
    private long qualifiedStreamMaxBytes;
    private long qualifiedFileMaxBytes;
    private long qualifiedScanMaxBytes;
    private boolean alertExceedsMaxQualified;
    private String host = "127.0.0.1";
    private int port = 3310;
    private int connectTimeoutMillis = 5000;
    private int readTimeoutMillis = 120000;
    private int totalTimeoutMillis = 120000;

    public boolean isQualified() { return qualified; }
    public void setQualified(boolean value) { qualified = value; }
    public String getQualificationReportSha256() { return qualificationReportSha256; }
    public void setQualificationReportSha256(String value) { qualificationReportSha256 = value; }
    public String getQualifiedDaemonVersion() { return qualifiedDaemonVersion; }
    public void setQualifiedDaemonVersion(String value) { qualifiedDaemonVersion = value; }
    public long getMaxInputBytes() { return maxInputBytes; }
    public void setMaxInputBytes(long value) { maxInputBytes = value; }
    public long getQualifiedStreamMaxBytes() { return qualifiedStreamMaxBytes; }
    public void setQualifiedStreamMaxBytes(long value) { qualifiedStreamMaxBytes = value; }
    public long getQualifiedFileMaxBytes() { return qualifiedFileMaxBytes; }
    public void setQualifiedFileMaxBytes(long value) { qualifiedFileMaxBytes = value; }
    public long getQualifiedScanMaxBytes() { return qualifiedScanMaxBytes; }
    public void setQualifiedScanMaxBytes(long value) { qualifiedScanMaxBytes = value; }
    public boolean isAlertExceedsMaxQualified() { return alertExceedsMaxQualified; }
    public void setAlertExceedsMaxQualified(boolean value) { alertExceedsMaxQualified = value; }
    public String getHost() { return host; }
    public void setHost(String value) { host = value; }
    public int getPort() { return port; }
    public void setPort(int value) { port = value; }
    public int getConnectTimeoutMillis() { return connectTimeoutMillis; }
    public void setConnectTimeoutMillis(int value) { connectTimeoutMillis = value; }
    public int getReadTimeoutMillis() { return readTimeoutMillis; }
    public void setReadTimeoutMillis(int value) { readTimeoutMillis = value; }
    public int getTotalTimeoutMillis() { return totalTimeoutMillis; }
    public void setTotalTimeoutMillis(int value) { totalTimeoutMillis = value; }
}
