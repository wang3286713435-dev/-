package com.zhuoyu.delivery.datasteward.stagedupload;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.model.ModelIntegrationRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ResumableUploadModelRoutingService {

    private final ModelIntegrationRepository models;
    private final EventApplicationService events;
    private final ObjectMapper objectMapper;

    public ResumableUploadModelRoutingService(
        ModelIntegrationRepository models,
        EventApplicationService events
    ) {
        this.models = models;
        this.events = events;
        this.objectMapper = new ObjectMapper();
    }

    public RouteResult route(RouteCommand command) {
        requireCommand(command);
        Long modelId = models.ensureProcessingUploadModel(
            command.projectId(), command.fileId(), modelName(command.originalName()),
            command.versionLabel(), command.userId()
        );
        if (modelId == null || modelId <= 0) {
            throw new BusinessException(
                "UPLOAD_MODEL_BINDING_FAILED", "模型身份绑定失败，文件尚未进入轻量化队列",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
        Long eventId = events.record(
            "MODEL", command.projectId(), "MODEL_INTEGRATION", String.valueOf(modelId),
            "model.lightweight.requested", command.userId(), "WEB", "模型已进入轻量化队列",
            payload(command, modelId)
        );
        if (eventId == null || eventId <= 0) {
            throw new BusinessException(
                "UPLOAD_MODEL_QUEUE_FAILED", "轻量化请求写入失败，文件尚未进入轻量化队列",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
        return new RouteResult(modelId, eventId);
    }

    public RouteResult registerStoredSource(RouteCommand command) {
        requireCommand(command);
        Long modelId = models.ensureProcessingUploadModel(command.projectId(), command.fileId(),
            modelName(command.originalName()), command.versionLabel(), command.userId());
        if (modelId == null || modelId <= 0) {
            throw new BusinessException("UPLOAD_MODEL_BINDING_FAILED", "模型源文件身份绑定失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        var publication = models.publishCurrentReadyRevision(command.projectId(), modelId, command.userId());
        if (publication.legacy() || !command.revisionId().equals(publication.revisionId())) {
            throw new BusinessException("UPLOAD_MODEL_BINDING_FAILED", "模型源文件固定版本不一致", HttpStatus.CONFLICT);
        }
        Long eventId = events.record("MODEL", command.projectId(), "MODEL_INTEGRATION", String.valueOf(modelId),
            "model.source.available", command.userId(), "WEB", "模型源文件已保存，尚未提交转换", payload(command, modelId));
        if (eventId == null || eventId <= 0) {
            throw new BusinessException("UPLOAD_MODEL_BINDING_FAILED", "模型源文件事件写入失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        return new RouteResult(modelId, eventId);
    }

    private String payload(RouteCommand command, Long modelId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("modelId", modelId);
        payload.put("fileId", command.fileId());
        payload.put("revisionId", command.revisionId());
        payload.put("objectVersionId", command.objectVersionId());
        payload.put("sourceUploadSessionId", command.sourceUploadSessionId());
        payload.put("originalName", command.originalName());
        payload.put("contentType", command.contentType());
        payload.put("sizeBytes", command.sizeBytes());
        payload.put("checksum", command.checksum());
        payload.put("versionLabel", command.versionLabel());
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new BusinessException(
                "UPLOAD_MODEL_QUEUE_PAYLOAD_FAILED", "轻量化请求生成失败，文件尚未进入轻量化队列",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    private static String modelName(String originalName) {
        String normalized = originalName.trim();
        int dot = normalized.lastIndexOf('.');
        return dot > 0 ? normalized.substring(0, dot) : normalized;
    }

    private static void requireCommand(RouteCommand command) {
        if (command == null || command.userId() == null || command.userId() <= 0
            || command.projectId() == null || command.projectId() <= 0
            || command.fileId() == null || command.fileId() <= 0
            || command.revisionId() == null || command.revisionId() <= 0
            || command.objectVersionId() == null || command.objectVersionId() <= 0
            || command.sourceUploadSessionId() == null || command.sourceUploadSessionId().isBlank()
            || command.originalName() == null || command.originalName().isBlank()
            || command.sizeBytes() <= 0 || command.checksum() == null || command.checksum().isBlank()
            || command.versionLabel() == null || command.versionLabel().isBlank()) {
            throw new BusinessException(
                "UPLOAD_MODEL_ROUTE_REQUIRED", "模型轻量化分流参数不完整", HttpStatus.BAD_REQUEST
            );
        }
    }

    public record RouteCommand(
        Long userId,
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId,
        String sourceUploadSessionId,
        String originalName,
        String contentType,
        long sizeBytes,
        String checksum,
        String versionLabel
    ) {
    }

    public record RouteResult(Long modelId, Long eventId) {
    }
}
