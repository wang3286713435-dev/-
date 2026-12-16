package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.file.TemporaryIfcIntranetGuard;
import com.zhuoyu.delivery.datasteward.stagedupload.TemporaryModelUploadPolicy;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class DataHubTemporaryIfcIntranetGuard implements TemporaryIfcIntranetGuard {

    private final TemporaryModelUploadPolicy temporaryPolicy;
    private final NamedParameterJdbcTemplate jdbc;
    private final boolean temporaryIfcIntranetOnly;

    public DataHubTemporaryIfcIntranetGuard(
        TemporaryModelUploadPolicy temporaryPolicy,
        NamedParameterJdbcTemplate jdbc,
        @Value("${delivery.collaboration.temporary-ifc-intranet-only:true}")
        boolean temporaryIfcIntranetOnly
    ) {
        this.temporaryPolicy = temporaryPolicy;
        this.jdbc = jdbc;
        this.temporaryIfcIntranetOnly = temporaryIfcIntranetOnly;
    }

    @Override
    public void requireAllowedOnPublicRoute(Long projectId, String sessionId, int entryOrdinal) {
        if (!temporaryIfcIntranetOnly || projectId == null || !temporaryPolicy.isTemporary(projectId)) {
            return;
        }
        List<String> names = jdbc.queryForList("""
            SELECT entry.original_name
            FROM data_file_upload_sessions session
            JOIN data_file_upload_entries entry ON entry.session_id = session.id
            WHERE session.id = :sessionId
              AND session.project_id = :projectId
              AND entry.entry_ordinal = :entryOrdinal
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("projectId", projectId)
            .addValue("entryOrdinal", entryOrdinal), String.class);
        if (names.isEmpty()) {
            return;
        }
        String name = names.getFirst();
        if (name != null && name.trim().toLowerCase(Locale.ROOT).endsWith(".ifc")) {
            throw new BusinessException(
                "TEMP_IFC_INTRANET_REQUIRED",
                "临时项目 IFC 模型当前仅支持公司内网快速通道上传，暂不支持外网上传。",
                HttpStatus.FORBIDDEN
            );
        }
    }
}
