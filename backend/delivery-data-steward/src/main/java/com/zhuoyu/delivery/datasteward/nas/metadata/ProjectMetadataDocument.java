package com.zhuoyu.delivery.datasteward.nas.metadata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** Values and version/time are frozen by the caller's durable intent, never generated here. */
public record ProjectMetadataDocument(int schemaVersion, long projectId, String projectCode,
    String projectName, BigDecimal projectProgressPercent, BigDecimal budgetAmount,
    String currencyCode, String contractClientName, String responsiblePerson,
    LocalDate plannedStartDate, LocalDate plannedDeliveryDate, long version, Instant updatedAt) {
    public static final int SCHEMA_VERSION = 1;
    public static final String DOCUMENT_TYPE = "ZHUOYU_PROJECT_ATTRIBUTES";
    public static final String FILE_NAME = "\u9879\u76ee\u5c5e\u6027.json";
    @Override public String toString() {
        return "ProjectMetadataDocument[projectId=" + projectId + ", version=" + version + "]";
    }
}
