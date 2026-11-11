package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDocumentTypeDetector;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class TemporaryModelUploadPolicy {
    private final NamedParameterJdbcTemplate jdbc;

    public TemporaryModelUploadPolicy(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean isTemporary(Long projectId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM core_projects WHERE id=:projectId AND deleted=0
                AND status='ACTIVE' AND asset_status='ACTIVE' AND asset_source='TEMPORARY')
            """, new MapSqlParameterSource("projectId", projectId), Boolean.class));
    }

    public static boolean isModelName(String name) {
        return Set.of("ifc", "rvt", "nwd", "nwc", "obj", "fbx", "gltf", "glb", "stl").contains(extension(name));
    }

    public static void requireSupportedStorageFormat(String name) {
        if (!com.zhuoyu.delivery.shared.contract.workspace.TemporaryWorkspaceDtos.MODEL_UPLOAD_FORMATS
            .contains(extension(name).toUpperCase(Locale.ROOT))) {
            throw new BusinessException("UPLOAD_MODEL_FORMAT_UNSUPPORTED", "当前模型格式尚不支持安全存档", HttpStatus.UNPROCESSABLE_ENTITY);
        }
    }

    public static String inspect(String name, InputStream input, long sizeBytes) throws IOException {
        requireSupportedStorageFormat(name);
        if ("obj".equals(extension(name))) {
            String prefix;
            try {
                prefix = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(input.readNBytes(64 * 1024))).toString();
            } catch (java.nio.charset.CharacterCodingException invalidText) { throw mismatch(); }
            var records = prefix.replaceFirst("^\\uFEFF", "").lines().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
            var record = java.util.regex.Pattern.compile("^(?:v|vn|vt|vp|f|l|p|o|g|s|usemtl|mtllib)(?:\\s+.*)?$");
            if (records.stream().anyMatch(line -> !record.matcher(line).matches())) throw mismatch();
            String number = "[-+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?";
            var vertex = java.util.regex.Pattern.compile("^v\\s+" + number + "\\s+" + number + "\\s+" + number + "(?:\\s+" + number + ")?\\s*$");
            var face = java.util.regex.Pattern.compile("^f(?:\\s+-?[0-9]+(?:/-?[0-9]*(?:/-?[0-9]+)?)?){3,}\\s*$");
            long vertices = records.stream().filter(line -> vertex.matcher(line).matches()).limit(3).count();
            boolean hasFace = records.stream().anyMatch(line -> face.matcher(line).matches());
            if (prefix.indexOf('\0') >= 0 || vertices < 3 || !hasFace) throw mismatch();
            return "model/obj";
        }
        String detected = new FieldUploadDocumentTypeDetector().detect(input, name, sizeBytes).contentType();
        if (!"application/ifc".equals(detected)) throw mismatch();
        return detected;
    }

    private static BusinessException mismatch() {
        return new BusinessException("UPLOAD_MODEL_CONTENT_MISMATCH", "模型扩展名与实际内容不符", HttpStatus.UNPROCESSABLE_ENTITY);
    }

    public static String extension(String name) {
        String normalized = name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
        int dot = normalized.lastIndexOf('.');
        return dot < 0 ? "" : normalized.substring(dot + 1);
    }
}
