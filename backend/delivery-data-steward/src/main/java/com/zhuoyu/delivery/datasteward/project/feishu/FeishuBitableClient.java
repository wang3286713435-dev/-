package com.zhuoyu.delivery.datasteward.project.feishu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class FeishuBitableClient {

    private final FeishuBitableProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public FeishuBitableClient(FeishuBitableProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(safeTimeout())
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    }

    public FeishuBitableReadResult readRecords(int maxRecords) {
        if (!properties.configured()) {
            throw new BusinessException("FEISHU_BITABLE_NOT_CONFIGURED",
                "飞书多维表格同步尚未完成配置", HttpStatus.PRECONDITION_FAILED);
        }
        String tenantToken = tenantAccessToken();
        int limit = Math.max(1, Math.min(maxRecords, Math.max(1, properties.getMaxRecords())));
        int pageSize = Math.max(1, Math.min(properties.getPageSize(), Math.min(500, limit)));
        List<FeishuBitableRecord> records = new ArrayList<>();
        String pageToken = "";
        do {
            FeishuBitablePage page = searchRecords(tenantToken, pageSize, pageToken);
            records.addAll(page.records());
            if (records.size() >= limit) {
                records = new ArrayList<>(records.subList(0, limit));
                break;
            }
            pageToken = page.pageToken();
            if (!page.hasMore()) {
                break;
            }
        } while (records.size() < limit);
        return new FeishuBitableReadResult(records, records.size());
    }

    public void updateRecord(String recordId, Map<String, Object> fields) {
        if (!properties.configured()) {
            throw new BusinessException("FEISHU_BITABLE_NOT_CONFIGURED",
                "飞书多维表格同步尚未完成配置", HttpStatus.PRECONDITION_FAILED);
        }
        if (!hasText(recordId)) {
            throw new BusinessException("FEISHU_BITABLE_RECORD_ID_MISSING",
                "缺少飞书记录 ID，不能回填项目属性", HttpStatus.BAD_REQUEST);
        }
        if (fields == null || fields.isEmpty()) {
            return;
        }
        String tenantToken = tenantAccessToken();
        String path = new StringBuilder()
            .append("/bitable/v1/apps/")
            .append(urlEncode(properties.getAppToken()))
            .append("/tables/")
            .append(urlEncode(properties.getTableId()))
            .append("/records/")
            .append(urlEncode(recordId))
            .toString();
        JsonNode root = sendJson("PUT", path, tenantToken, toJson(Map.of("fields", fields)),
            "FEISHU_BITABLE_UPDATE_FAILED");
        int code = root.path("code").asInt(-1);
        if (code != 0) {
            throw new BusinessException("FEISHU_BITABLE_UPDATE_FAILED",
                "飞书多维表格回填失败，请检查应用写入权限和字段类型", HttpStatus.BAD_GATEWAY);
        }
    }

    private String tenantAccessToken() {
        Map<String, Object> body = Map.of(
            "app_id", properties.getAppId(),
            "app_secret", properties.getAppSecret()
        );
        JsonNode root = postJson(
            "/auth/v3/tenant_access_token/internal",
            "",
            toJson(body),
            "FEISHU_TENANT_TOKEN_FAILED"
        );
        int code = root.path("code").asInt(-1);
        if (code != 0) {
            throw new BusinessException("FEISHU_TENANT_TOKEN_FAILED",
                "飞书访问令牌获取失败，请检查应用凭证和表格权限", HttpStatus.BAD_GATEWAY);
        }
        String token = text(root.path("tenant_access_token"));
        if (token.isBlank()) {
            throw new BusinessException("FEISHU_TENANT_TOKEN_MISSING",
                "飞书访问令牌响应为空", HttpStatus.BAD_GATEWAY);
        }
        return token;
    }

    private FeishuBitablePage searchRecords(String tenantToken, int pageSize, String pageToken) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (hasText(properties.getViewId())) {
            body.put("view_id", properties.getViewId().trim());
        }
        StringBuilder path = new StringBuilder()
            .append("/bitable/v1/apps/")
            .append(urlEncode(properties.getAppToken()))
            .append("/tables/")
            .append(urlEncode(properties.getTableId()))
            .append("/records/search?page_size=")
            .append(pageSize);
        if (hasText(pageToken)) {
            path.append("&page_token=").append(urlEncode(pageToken));
        }
        JsonNode root = postJson(path.toString(), tenantToken, toJson(body), "FEISHU_BITABLE_SEARCH_FAILED");
        int code = root.path("code").asInt(-1);
        if (code != 0) {
            throw new BusinessException("FEISHU_BITABLE_SEARCH_FAILED",
                "飞书多维表格读取失败，请检查 app_token、table_id、view_id 和应用权限", HttpStatus.BAD_GATEWAY);
        }
        JsonNode data = root.path("data");
        List<FeishuBitableRecord> records = new ArrayList<>();
        JsonNode items = data.path("items");
        if (items.isArray()) {
            for (JsonNode item : items) {
                String recordId = text(item.path("record_id"));
                Map<String, String> fields = new LinkedHashMap<>();
                JsonNode fieldNode = item.path("fields");
                if (fieldNode.isObject()) {
                    fieldNode.fields().forEachRemaining(entry ->
                        fields.put(entry.getKey(), valueToText(entry.getValue()))
                    );
                }
                records.add(new FeishuBitableRecord(recordId, fields));
            }
        }
        return new FeishuBitablePage(records, data.path("has_more").asBoolean(false), text(data.path("page_token")));
    }

    private JsonNode postJson(String path, String bearerToken, String body, String errorCode) {
        return sendJson("POST", path, bearerToken, body, errorCode);
    }

    private JsonNode sendJson(String method, String path, String bearerToken, String body, String errorCode) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(stripTrailingSlash(properties.getBaseUrl()) + normalizePath(path)))
            .timeout(safeTimeout())
            .header("Content-Type", "application/json");
        if ("PUT".equalsIgnoreCase(method)) {
            builder.PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        if (hasText(bearerToken)) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new BusinessException(errorCode,
                    "飞书接口返回异常状态：" + response.statusCode(), HttpStatus.BAD_GATEWAY);
            }
            return objectMapper.readTree(response.body());
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(errorCode, "飞书接口暂时不可用", HttpStatus.BAD_GATEWAY);
        }
    }

    private String valueToText(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        if (node.isTextual() || node.isNumber() || node.isBoolean()) {
            return node.asText();
        }
        if (node.isArray()) {
            List<String> values = new ArrayList<>();
            for (JsonNode item : node) {
                String value = valueToText(item);
                if (!value.isBlank()) {
                    values.add(value);
                }
            }
            return String.join("；", values);
        }
        if (node.isObject()) {
            for (String key : List.of("text", "name", "email", "en_name", "zh_name")) {
                String value = text(node.path(key));
                if (!value.isBlank()) {
                    return value;
                }
            }
            JsonNode valueNode = node.path("value");
            if (!valueNode.isMissingNode() && !valueNode.isNull()) {
                return valueToText(valueNode);
            }
        }
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            return "";
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private Duration safeTimeout() {
        Duration timeout = properties.getTimeout();
        return timeout == null || timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(15) : timeout;
    }

    private static String stripTrailingSlash(String value) {
        if (!hasText(value)) {
            return "https://open.feishu.cn/open-apis";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String normalizePath(String value) {
        if (!hasText(value)) {
            return "/";
        }
        return value.startsWith("/") ? value : "/" + value;
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? "" : node.asText("");
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private record FeishuBitablePage(
        List<FeishuBitableRecord> records,
        boolean hasMore,
        String pageToken
    ) {
    }

    public record FeishuBitableReadResult(
        List<FeishuBitableRecord> records,
        int recordCount
    ) {
    }

    public record FeishuBitableRecord(
        String recordId,
        Map<String, String> fields
    ) {
    }
}
