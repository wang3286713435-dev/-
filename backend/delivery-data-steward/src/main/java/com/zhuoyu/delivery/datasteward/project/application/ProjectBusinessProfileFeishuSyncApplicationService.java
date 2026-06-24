package com.zhuoyu.delivery.datasteward.project.application;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncHealthResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportResponse;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableClient;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableClient.FeishuBitableReadResult;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableClient.FeishuBitableRecord;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ProjectBusinessProfileFeishuSyncApplicationService {

    private static final String SOURCE_NAME = "FEISHU_BITABLE_API";

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final FeishuBitableProperties properties;
    private final FeishuBitableClient feishuBitableClient;
    private final ProjectBusinessProfileApplicationService importService;

    public ProjectBusinessProfileFeishuSyncApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        FeishuBitableProperties properties,
        FeishuBitableClient feishuBitableClient,
        ProjectBusinessProfileApplicationService importService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.feishuBitableClient = feishuBitableClient;
        this.importService = importService;
    }

    public ProjectBusinessProfileFeishuSyncHealthResponse health(Long userId) {
        requireSuperAdmin(userId);
        boolean appCredentialConfigured = hasText(properties.getAppId()) && hasText(properties.getAppSecret());
        boolean bitableAppConfigured = hasText(properties.getAppToken());
        boolean tableIdConfigured = hasText(properties.getTableId());
        boolean viewIdConfigured = hasText(properties.getViewId());
        boolean configured = properties.configured();
        String status = configured ? "READY" : (properties.isEnabled() ? "NOT_CONFIGURED" : "DISABLED");
        String reason = configured ? "" : unavailableReason(appCredentialConfigured, bitableAppConfigured, tableIdConfigured);
        return new ProjectBusinessProfileFeishuSyncHealthResponse(
            properties.isEnabled(),
            configured,
            status,
            safeBaseUrl(properties.getBaseUrl()),
            appCredentialConfigured,
            bitableAppConfigured,
            tableIdConfigured,
            viewIdConfigured,
            properties.getPageSize(),
            properties.getMaxRecords(),
            reason
        );
    }

    public ProjectBusinessProfileFeishuSyncResponse preview(Long userId, ProjectBusinessProfileFeishuSyncRequest request) {
        requireSuperAdmin(userId);
        FeishuBitableReadResult readResult = readFeishu(request);
        ProjectBusinessProfileImportResponse preview = importService.previewBusinessProfileImport(
            userId,
            new ProjectBusinessProfileImportRequest(SOURCE_NAME, toCsv(readResult.records()), false)
        );
        return new ProjectBusinessProfileFeishuSyncResponse(
            SOURCE_NAME,
            false,
            true,
            readResult.recordCount(),
            maxRecords(request),
            preview
        );
    }

    public ProjectBusinessProfileFeishuSyncResponse apply(Long userId, ProjectBusinessProfileFeishuSyncRequest request) {
        requireSuperAdmin(userId);
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new BusinessException("FEISHU_BITABLE_SYNC_NOT_CONFIRMED",
                "从飞书同步项目属性前需要先确认", HttpStatus.BAD_REQUEST);
        }
        FeishuBitableReadResult readResult = readFeishu(request);
        ProjectBusinessProfileImportResponse applied = importService.applyBusinessProfileImport(
            userId,
            new ProjectBusinessProfileImportRequest(SOURCE_NAME, toCsv(readResult.records()), true)
        );
        return new ProjectBusinessProfileFeishuSyncResponse(
            SOURCE_NAME,
            true,
            true,
            readResult.recordCount(),
            maxRecords(request),
            applied
        );
    }

    private FeishuBitableReadResult readFeishu(ProjectBusinessProfileFeishuSyncRequest request) {
        if (!properties.configured()) {
            throw new BusinessException("FEISHU_BITABLE_NOT_CONFIGURED",
                "飞书多维表格同步尚未完成配置", HttpStatus.PRECONDITION_FAILED);
        }
        return feishuBitableClient.readRecords(maxRecords(request));
    }

    private String toCsv(List<FeishuBitableRecord> records) {
        if (records == null || records.isEmpty()) {
            throw new BusinessException("FEISHU_BITABLE_NO_RECORDS",
                "飞书多维表格没有读取到项目记录", HttpStatus.BAD_REQUEST);
        }
        Set<String> headers = new LinkedHashSet<>();
        headers.add("飞书记录ID");
        for (FeishuBitableRecord record : records) {
            headers.addAll(record.fields().keySet());
        }
        List<String> headerList = new ArrayList<>(headers);
        StringBuilder csv = new StringBuilder();
        csv.append(csvRow(headerList));
        for (FeishuBitableRecord record : records) {
            List<String> row = new ArrayList<>();
            for (String header : headerList) {
                row.add("飞书记录ID".equals(header) ? record.recordId() : record.fields().getOrDefault(header, ""));
            }
            csv.append('\n').append(csvRow(row));
        }
        return csv.toString();
    }

    private String csvRow(List<String> values) {
        return values.stream().map(this::csvEscape).reduce((left, right) -> left + "," + right).orElse("");
    }

    private String csvEscape(String value) {
        String text = value == null ? "" : value;
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private int maxRecords(ProjectBusinessProfileFeishuSyncRequest request) {
        int requested = request == null || request.maxRecords() == null ? properties.getMaxRecords() : request.maxRecords();
        return Math.max(1, Math.min(requested, Math.max(1, properties.getMaxRecords())));
    }

    private void requireSuperAdmin(Long userId) {
        if (isSuperAdmin(userId)) {
            return;
        }
        throw new BusinessException("FEISHU_BITABLE_SYNC_FORBIDDEN",
            "只有超级管理员可以读取飞书项目统计表", HttpStatus.FORBIDDEN);
    }

    private boolean isSuperAdmin(Long userId) {
        if (userId == null) {
            return false;
        }
        List<String> rows = jdbcTemplate.query("""
            SELECT username
            FROM core_users
            WHERE id = :userId
              AND status = 'ACTIVE'
              AND deleted = 0
            LIMIT 1
            """, new MapSqlParameterSource("userId", userId), (rs, rowNum) -> rs.getString("username"));
        String username = rows.isEmpty() ? null : rows.get(0);
        return "admin".equalsIgnoreCase(username);
    }

    private String unavailableReason(boolean appCredentialConfigured, boolean bitableAppConfigured, boolean tableIdConfigured) {
        if (!properties.isEnabled()) {
            return "FEISHU_SYNC_DISABLED";
        }
        if (!appCredentialConfigured) {
            return "FEISHU_APP_CREDENTIAL_MISSING";
        }
        if (!bitableAppConfigured) {
            return "FEISHU_BITABLE_APP_MISSING";
        }
        if (!tableIdConfigured) {
            return "FEISHU_TABLE_ID_MISSING";
        }
        return "FEISHU_SYNC_NOT_CONFIGURED";
    }

    private static String safeBaseUrl(String baseUrl) {
        if (!hasText(baseUrl)) {
            return "https://open.feishu.cn/open-apis";
        }
        return baseUrl;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
