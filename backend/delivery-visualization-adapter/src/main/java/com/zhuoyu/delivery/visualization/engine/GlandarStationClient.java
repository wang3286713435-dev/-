package com.zhuoyu.delivery.visualization.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.ProxySelector;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class GlandarStationClient {

    private static final int BIM_ENGINE_TYPE = 2;
    private static final String UPLOAD_PATH = "/api/app/model/SplitUploadFile";
    private static final String DIRECT_UPLOAD_PATH = "/api/app/model/upload-file";
    private static final String QUERY_PATH = "/api/app/model/query-model-info";
    private static final String COMPONENT_PROPERTY_PATH = "/api/app/model/property-data-by-externalid";
    private static final long DIRECT_UPLOAD_MAX_BYTES = 64L * 1024L * 1024L;

    private final GlandarEngineSettings settings;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public GlandarStationClient(GlandarEngineSettings settings, ObjectMapper objectMapper) {
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
            .proxy(ProxySelector.of(null))
            .connectTimeout(Duration.ofSeconds(10))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    }

    public UploadResult upload(UploadCommand command, InputStream source, long sizeBytes) {
        requireReady();
        int chunkSize = settings.uploadChunkSizeBytes();
        if (sizeBytes >= 0 && sizeBytes <= DIRECT_UPLOAD_MAX_BYTES) {
            return uploadDirect(command, source);
        }
        int chunks = Math.max(1, (int) Math.ceil(sizeBytes / (double) chunkSize));
        String inputJson = inputJson(command);
        String lightweightName = command.lightweightName();
        try (InputStream inputStream = source) {
            for (int chunk = 0; chunk < chunks; chunk++) {
                byte[] bytes = inputStream.readNBytes(chunkSize);
                if (bytes.length == 0 && sizeBytes > 0) {
                    throw new BusinessException("ENGINE_UPLOAD_STREAM_ENDED",
                        "轻量化任务提交失败：模型流读取提前结束", HttpStatus.PRECONDITION_FAILED);
                }
                String responseBody = postMultipart(command.fileName(), chunk, chunks, inputJson, bytes);
                JsonNode root = parseJson(responseBody, "ENGINE_UPLOAD_RESPONSE_INVALID");
                if (root.path("code").asInt(0) != 1) {
                    throw new BusinessException("ENGINE_UPLOAD_FAILED",
                        "轻量化任务提交失败：" + safeMessage(root.path("codeMsg").asText()), HttpStatus.PRECONDITION_FAILED);
                }
                String returnedName = root.path("datas").path("lightweightName").asText(null);
                if (hasText(returnedName)) {
                    lightweightName = returnedName.trim();
                }
                if (sizeBytes == 0) {
                    break;
                }
            }
            return new UploadResult(lightweightName, objectMapper.writeValueAsString(Map.of(
                "code", 1,
                "codeMsg", "上传成功",
                "lightweightName", lightweightName,
                "chunks", chunks
            )));
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("ENGINE_UPLOAD_FAILED", "轻量化任务提交失败：模型流读取失败",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    public QueryResult query(String lightweightName) {
        requireReady();
        if (!hasText(lightweightName)) {
            throw new BusinessException("ENGINE_TASK_NOT_FOUND", "轻量化任务名为空", HttpStatus.NOT_FOUND);
        }
        String url = settings.stationApiBase() + QUERY_PATH + "?LightweightName="
            + URLEncoder.encode(lightweightName, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Token", settings.stationToken())
            .POST(HttpRequest.BodyPublishers.ofString(""))
            .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new BusinessException("ENGINE_API_UNREACHABLE", "轻量化任务查询失败：引擎接口不可用",
                    HttpStatus.PRECONDITION_FAILED);
            }
            JsonNode root = parseJson(response.body(), "ENGINE_QUERY_RESPONSE_INVALID");
            if (root.path("code").asInt(0) != 1) {
                throw new BusinessException("ENGINE_TASK_NOT_FOUND",
                    "轻量化任务查询失败：" + safeMessage(root.path("codeMsg").asText()), HttpStatus.NOT_FOUND);
            }
            JsonNode item = firstData(root.path("datas"));
            if (item == null || item.isMissingNode() || item.isNull()) {
                return new QueryResult("RUNNING", 30, null, false, null, "Station 暂未返回任务明细", response.body());
            }
            int stationStatus = item.path("status").asInt(-1);
            String stationDescription = safeMessage(item.path("statusDescription").asText());
            String modelAccessAddress = normalizeModelAccessAddress(lightweightName, item.path("modelAccessAddress").asText(null));
            if (stationStatus == 100) {
                return new QueryResult("READY", 100, modelAccessAddress, hasText(modelAccessAddress),
                    null, defaultText(stationDescription, "轻量化成功"), response.body());
            }
            if (stationStatus < 0) {
                return new QueryResult("FAILED", 0, null, false, "ENGINE_TRANSCODE_FAILED",
                    defaultText(stationDescription, "轻量化转换失败"), response.body());
            }
            return new QueryResult("RUNNING", 60, null, false, null,
                defaultText(stationDescription, "轻量化转换中"), response.body());
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("ENGINE_API_UNREACHABLE", "轻量化任务查询失败：引擎接口不可达",
                HttpStatus.PRECONDITION_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new BusinessException("ENGINE_API_UNREACHABLE", "轻量化任务查询被中断",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    public ComponentPropertyResult componentProperties(String lightweightName, String externalId) {
        requireReady();
        if (!hasText(lightweightName) || !hasText(externalId)) {
            throw new BusinessException("ENGINE_COMPONENT_PROPERTY_INPUT_INVALID",
                "构件属性查询缺少轻量化名称或构件 ID", HttpStatus.BAD_REQUEST);
        }
        String url = settings.stationApiBase() + COMPONENT_PROPERTY_PATH
            + "?LightweightName=" + URLEncoder.encode(lightweightName, StandardCharsets.UTF_8)
            + "&ExternalId=" + URLEncoder.encode(externalId, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Token", settings.stationToken())
            .GET()
            .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new BusinessException("ENGINE_COMPONENT_PROPERTY_UNREACHABLE",
                    "构件属性查询失败：引擎接口不可用", HttpStatus.PRECONDITION_FAILED);
            }
            JsonNode root = parseJson(response.body(), "ENGINE_COMPONENT_PROPERTY_RESPONSE_INVALID");
            if (root.path("code").asInt(0) != 1) {
                throw new BusinessException("ENGINE_COMPONENT_PROPERTY_FAILED",
                    "构件属性查询失败：" + safeMessage(root.path("codeMsg").asText()), HttpStatus.PRECONDITION_FAILED);
            }
            List<ComponentPropertyRow> rows = new ArrayList<>();
            JsonNode datas = root.path("datas");
            if (datas != null && datas.isArray()) {
                for (JsonNode item : datas) {
                    rows.add(new ComponentPropertyRow(
                        item.path("externalId").asText(null),
                        item.path("propertyTypeName").asText(null),
                        item.path("propertySetName").asText(null),
                        item.path("propertyname").asText(null),
                        item.path("value").asText(null),
                        item.path("groupname").asText(null)
                    ));
                }
            }
            return new ComponentPropertyResult(rows, response.body());
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("ENGINE_COMPONENT_PROPERTY_UNREACHABLE",
                "构件属性查询失败：引擎接口不可达", HttpStatus.PRECONDITION_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new BusinessException("ENGINE_COMPONENT_PROPERTY_UNREACHABLE",
                "构件属性查询被中断", HttpStatus.PRECONDITION_FAILED);
        }
    }

    public ModelOutputProbe probeModelOutput(String modelAccessAddress) {
        if (!hasText(modelAccessAddress)) {
            return new ModelOutputProbe(false, "葛兰岱尔未返回模型输出地址。");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(modelAccessAddress))
            .timeout(Duration.ofSeconds(8))
            .GET()
            .build();
        try {
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            String contentType = response.headers().firstValue("content-type").orElse("");
            if (response.statusCode() >= 200 && response.statusCode() < 300
                && !contentType.toLowerCase(Locale.ROOT).contains("text/html")) {
                return new ModelOutputProbe(true, "");
            }
            return new ModelOutputProbe(false, "葛兰岱尔模型输出服务返回异常：HTTP " + response.statusCode());
        } catch (IOException exception) {
            return new ModelOutputProbe(false, "葛兰岱尔模型输出服务不可达：" + exception.getClass().getSimpleName());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new ModelOutputProbe(false, "葛兰岱尔模型输出服务检查被中断。");
        } catch (IllegalArgumentException exception) {
            return new ModelOutputProbe(false, "葛兰岱尔模型输出地址格式异常。");
        }
    }

    public StaticAssetResult fetchStaticAsset(String relativePath) {
        String safePath = safeStaticAssetPath(relativePath);
        String stationWebBase = settings.stationWebBase();
        if (!hasText(stationWebBase)) {
            throw new BusinessException("GLANDAR_STATIC_BASE_MISSING",
                "葛兰岱尔 Viewer 静态资源地址未配置", HttpStatus.PRECONDITION_FAILED);
        }
        String url = stationStaticRoot(stationWebBase) + "/" + encodePath(safePath);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(15))
            .GET()
            .build();
        try {
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body() == null) {
                throw new BusinessException("GLANDAR_STATIC_UNREACHABLE",
                    "葛兰岱尔 Viewer 静态资源不可用：HTTP " + response.statusCode(), HttpStatus.BAD_GATEWAY);
            }
            String contentType = response.headers().firstValue("content-type").orElse(contentTypeForPath(safePath));
            return new StaticAssetResult(safePath, contentType, response.body());
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("GLANDAR_STATIC_UNREACHABLE",
                "葛兰岱尔 Viewer 静态资源不可达", HttpStatus.BAD_GATEWAY);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new BusinessException("GLANDAR_STATIC_UNREACHABLE",
                "葛兰岱尔 Viewer 静态资源读取被中断", HttpStatus.BAD_GATEWAY);
        }
    }

    public ModelOutputAssetResult fetchModelOutputAsset(String lightweightName, String fileName) {
        String safeLightweightName = safeModelOutputSegment(lightweightName, "lightweightName");
        String safeFileName = safeModelOutputPath(fileName);
        String url = trimTrailingSlash(settings.stationApiBase()) + "/Tools/output/model/"
            + URLEncoder.encode(safeLightweightName, StandardCharsets.UTF_8).replace("+", "%20")
            + "/"
            + encodePath(safeFileName);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build();
        try {
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            String contentType = response.headers().firstValue("content-type").orElse(contentTypeForPath(safeFileName));
            if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body() == null
                || contentType.toLowerCase(Locale.ROOT).contains("text/html")) {
                throw new BusinessException("GLANDAR_MODEL_OUTPUT_UNREACHABLE",
                    "葛兰岱尔模型输出文件不可用：HTTP " + response.statusCode(), HttpStatus.BAD_GATEWAY);
            }
            return new ModelOutputAssetResult(safeLightweightName, safeFileName, contentType, response.body());
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("GLANDAR_MODEL_OUTPUT_UNREACHABLE",
                "葛兰岱尔模型输出服务不可达", HttpStatus.BAD_GATEWAY);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new BusinessException("GLANDAR_MODEL_OUTPUT_UNREACHABLE",
                "葛兰岱尔模型输出读取被中断", HttpStatus.BAD_GATEWAY);
        }
    }

    private String postMultipart(String fileName, int chunk, int chunks, String inputJson, byte[] fileBytes) {
        String boundary = "----delivery-glandar-" + UUID.randomUUID();
        byte[] body = multipartBody(boundary, fileName, chunk, chunks, inputJson, fileBytes);
        HttpRequest request = HttpRequest.newBuilder(URI.create(settings.stationApiBase() + UPLOAD_PATH))
            .timeout(Duration.ofMinutes(3))
            .header("Token", settings.stationToken())
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new BusinessException("ENGINE_UPLOAD_FAILED", "轻量化任务提交失败：引擎接口返回 HTTP "
                    + response.statusCode(),
                    HttpStatus.PRECONDITION_FAILED);
            }
            return response.body();
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("ENGINE_API_UNREACHABLE", "轻量化任务提交失败：引擎接口不可达（"
                + exception.getClass().getSimpleName() + "）",
                HttpStatus.PRECONDITION_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new BusinessException("ENGINE_UPLOAD_FAILED", "轻量化任务提交被中断",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    private UploadResult uploadDirect(UploadCommand command, InputStream source) {
        String inputJson = inputJson(command);
        String url = settings.stationApiBase() + DIRECT_UPLOAD_PATH;
        String boundary = "----delivery-glandar-direct-" + UUID.randomUUID();
        try (InputStream inputStream = source) {
            byte[] bytes = inputStream.readAllBytes();
            byte[] body = directMultipartBody(boundary, command.fileName(), inputJson, bytes);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(5))
                .header("Token", settings.stationToken())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new BusinessException("ENGINE_UPLOAD_FAILED", "轻量化任务直接提交失败：引擎接口返回 HTTP "
                    + response.statusCode(), HttpStatus.PRECONDITION_FAILED);
            }
            JsonNode root = parseJson(response.body(), "ENGINE_UPLOAD_RESPONSE_INVALID");
            if (root.path("code").asInt(0) != 1) {
                throw new BusinessException("ENGINE_UPLOAD_FAILED",
                    "轻量化任务直接提交失败：" + safeMessage(root.path("codeMsg").asText()), HttpStatus.PRECONDITION_FAILED);
            }
            String returnedName = root.path("datas").path("lightweightName").asText(null);
            return new UploadResult(hasText(returnedName) ? returnedName.trim() : command.lightweightName(), response.body());
        } catch (BusinessException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BusinessException("ENGINE_UPLOAD_FAILED", "轻量化任务直接提交失败：模型流读取失败",
                HttpStatus.PRECONDITION_FAILED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new BusinessException("ENGINE_UPLOAD_FAILED", "轻量化任务直接提交被中断",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    private byte[] directMultipartBody(String boundary, String fileName, String inputJson, byte[] fileBytes) {
        StringBuilder builder = new StringBuilder();
        appendField(builder, boundary, "input", inputJson);
        builder.append("--").append(boundary).append("\r\n");
        builder.append("Content-Disposition: form-data; name=\"file\"; filename=\"")
            .append(safeFileName(fileName)).append("\"\r\n");
        builder.append("Content-Type: application/octet-stream\r\n\r\n");
        byte[] header = builder.toString().getBytes(StandardCharsets.UTF_8);
        byte[] footer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[header.length + fileBytes.length + footer.length];
        System.arraycopy(header, 0, body, 0, header.length);
        System.arraycopy(fileBytes, 0, body, header.length, fileBytes.length);
        System.arraycopy(footer, 0, body, header.length + fileBytes.length, footer.length);
        return body;
    }

    private byte[] multipartBody(String boundary, String fileName, int chunk, int chunks, String inputJson, byte[] fileBytes) {
        StringBuilder builder = new StringBuilder();
        appendField(builder, boundary, "chunk", String.valueOf(chunk));
        appendField(builder, boundary, "chunks", String.valueOf(chunks));
        appendField(builder, boundary, "input", inputJson);
        builder.append("--").append(boundary).append("\r\n")
            .append("Content-Disposition: form-data; name=\"file\"; filename=\"")
            .append(safeFileName(fileName)).append("\"\r\n")
            .append("Content-Type: application/octet-stream\r\n\r\n");
        byte[] header = builder.toString().getBytes(StandardCharsets.UTF_8);
        byte[] footer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[header.length + fileBytes.length + footer.length];
        System.arraycopy(header, 0, body, 0, header.length);
        System.arraycopy(fileBytes, 0, body, header.length, fileBytes.length);
        System.arraycopy(footer, 0, body, header.length + fileBytes.length, footer.length);
        return body;
    }

    private void appendField(StringBuilder builder, String boundary, String name, String value) {
        builder.append("--").append(boundary).append("\r\n")
            .append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
            .append(value == null ? "" : value)
            .append("\r\n");
    }

    private String inputJson(UploadCommand command) {
        Map<String, Object> config = new HashMap<>();
        config.put("style", 1);
        config.put("accuracy", 5);
        config.put("drawing", 0);
        config.put("locationType", 3);
        config.put("unitRatio", 0.001);
        config.put("isInstance", 1);
        config.put("maxCountInstance", 100);
        config.put("engineType", BIM_ENGINE_TYPE);
        config.put("srs", "");
        config.put("srsOrigin", new Object[]{});
        config.put("longitude", 1.9958732553751939);
        config.put("latitude", 0.46945336105306534);
        config.put("transHeight", 0);
        config.put("flipY", 0);
        config.put("faceNumLimit", 1000000);
        config.put("textureLimit", 10240);
        config.put("textureSizePercent", 50);
        config.put("textureQuality", 30);
        config.put("combineTexture", 1);
        config.put("blockRender", 1);
        config.put("useGisCS", 1);
        config.put("materialType", 0);
        config.put("compressionLevel", 10);
        config.put("quantizePositionBits", 20);
        config.put("quantizeNormalBits", 10);
        config.put("quantizeTexcoordBits", 16);
        config.put("ktx2", 0);
        config.put("separateTextures", 0);
        config.put("separate", 0);
        config.put("acs", 0);
        config.put("language", 0);
        config.put("schedule", 0);
        config.put("combineResult", 0);
        config.put("dbTreeType", 1);
        config.put("dbPropertyType", 1);
        config.put("simplification", 0);
        config.put("generateSubMesh", 0);
        config.put("residentRatio", 0.5);
        config.put("correctWinding", 0);
        Map<String, Object> input = new HashMap<>();
        input.put("Name", command.fileName());
        input.put("LightweightName", command.lightweightName());
        input.put("InitiatingUser", "delivery-platform");
        input.put("UniqueCode", command.uniqueCode());
        input.put("Priority", "203");
        input.put("ModelUploadUrl", "");
        input.put("OtherInfo", command.safeOtherInfo());
        input.put("ConfigJson", config);
        try {
            return objectMapper.writeValueAsString(input);
        } catch (IOException exception) {
            throw new BusinessException("ENGINE_INPUT_SERIALIZE_FAILED", "轻量化任务参数生成失败",
                HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private JsonNode parseJson(String body, String code) {
        try {
            return objectMapper.readTree(defaultText(body, "{}"));
        } catch (IOException exception) {
            throw new BusinessException(code, "轻量化引擎返回内容无法解析", HttpStatus.PRECONDITION_FAILED);
        }
    }

    private JsonNode firstData(JsonNode datas) {
        if (datas == null || datas.isMissingNode() || datas.isNull()) {
            return null;
        }
        if (datas.isArray()) {
            Iterator<JsonNode> iterator = datas.elements();
            return iterator.hasNext() ? iterator.next() : null;
        }
        return datas;
    }

    private String normalizeModelAccessAddress(String lightweightName, String returnedAddress) {
        // Station 返回的地址属于不可信输入；只接受其任务状态，不接受其主机或路径。
        String name = lightweightName == null ? "" : lightweightName.trim();
        if (!hasText(name) || name.contains("/") || name.contains("\\") || name.contains("..")
            || name.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(
                "GLANDAR_MODEL_OUTPUT_PATH_FORBIDDEN",
                "葛兰岱尔模型输出路径不允许访问：lightweightName",
                HttpStatus.BAD_REQUEST
            );
        }
        String encodedName = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return trimTrailingSlash(settings.stationApiBase())
            + "/Tools/output/model/" + encodedName + "/root.glt";
    }

    private void requireReady() {
        if (!settings.readyForHandshake()) {
            throw new BusinessException("ENGINE_TOKEN_MISSING", "葛兰岱尔引擎配置不完整，不能提交真实转换",
                HttpStatus.PRECONDITION_FAILED);
        }
    }

    private String safeFileName(String fileName) {
        return defaultText(fileName, "model.rvt").replace("\"", "");
    }

    private String safeMessage(String value) {
        if (!hasText(value)) {
            return "";
        }
        return value.replace(settings.stationToken(), "***");
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String safeStaticAssetPath(String relativePath) {
        String value = relativePath == null ? "" : relativePath.trim().replace('\\', '/');
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        if (!hasText(value) || value.contains("..") || value.contains("//")
            || !value.startsWith("ThreeJsEngine/")) {
            throw new BusinessException("GLANDAR_STATIC_PATH_FORBIDDEN",
                "葛兰岱尔 Viewer 静态资源路径不允许访问", HttpStatus.BAD_REQUEST);
        }
        return value;
    }

    private String safeModelOutputSegment(String value, String fieldName) {
        String segment = value == null ? "" : value.trim();
        if (!hasText(segment) || segment.contains("/") || segment.contains("\\") || segment.contains("..")
            || !segment.matches("[A-Za-z0-9._-]+")) {
            throw new BusinessException("GLANDAR_MODEL_OUTPUT_PATH_FORBIDDEN",
                "葛兰岱尔模型输出路径不允许访问：" + fieldName, HttpStatus.BAD_REQUEST);
        }
        return segment;
    }

    private String safeModelOutputPath(String value) {
        String path = value == null ? "" : value.trim().replace('\\', '/');
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (!hasText(path) || path.contains("..") || path.contains("//")) {
            throw new BusinessException("GLANDAR_MODEL_OUTPUT_PATH_FORBIDDEN",
                "葛兰岱尔模型输出路径不允许访问：fileName", HttpStatus.BAD_REQUEST);
        }
        for (String segment : path.split("/")) {
            if (segment.isBlank() || !segment.matches("[A-Za-z0-9._-]+")) {
                throw new BusinessException("GLANDAR_MODEL_OUTPUT_PATH_FORBIDDEN",
                    "葛兰岱尔模型输出路径不允许访问：fileName", HttpStatus.BAD_REQUEST);
            }
        }
        return path;
    }

    private String trimTrailingSlash(String value) {
        String result = defaultText(value, "");
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private String stationStaticRoot(String stationWebBase) {
        String root = stationWebBase;
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        if (root.endsWith("/static")) {
            return root;
        }
        if (root.endsWith("/static/ThreeJsEngine")) {
            return root.substring(0, root.length() - "/ThreeJsEngine".length());
        }
        return root + "/static";
    }

    private String encodePath(String path) {
        String[] segments = path.split("/");
        List<String> encoded = new ArrayList<>();
        for (String segment : segments) {
            if (!segment.isBlank()) {
                encoded.add(URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"));
            }
        }
        return String.join("/", encoded);
    }

    private String contentTypeForPath(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".js")) {
            return "application/javascript;charset=UTF-8";
        }
        if (lower.endsWith(".wasm")) {
            return "application/wasm";
        }
        if (lower.endsWith(".json")) {
            return "application/json;charset=UTF-8";
        }
        if (lower.endsWith(".css")) {
            return "text/css;charset=UTF-8";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return "application/octet-stream";
    }

    private static String defaultText(String value, String fallback) {
        return hasText(value) ? value : fallback;
    }

    public record UploadCommand(
        String fileName,
        String lightweightName,
        String uniqueCode,
        String safeOtherInfo
    ) {
    }

    public record UploadResult(
        String lightweightName,
        String stationRecordJson
    ) {
    }

    public record QueryResult(
        String status,
        Integer progressPercent,
        String modelAccessAddress,
        Boolean viewerAvailable,
        String errorCode,
        String message,
        String stationRecordJson
    ) {
    }

    public record ComponentPropertyResult(
        List<ComponentPropertyRow> rows,
        String stationRecordJson
    ) {
    }

    public record ComponentPropertyRow(
        String externalId,
        String propertyTypeName,
        String propertySetName,
        String propertyName,
        String value,
        String groupName
    ) {
    }

    public record ModelOutputProbe(
        Boolean readable,
        String message
    ) {
    }

    public record StaticAssetResult(
        String relativePath,
        String contentType,
        byte[] body
    ) {
    }

    public record ModelOutputAssetResult(
        String lightweightName,
        String fileName,
        String contentType,
        byte[] body
    ) {
    }
}
