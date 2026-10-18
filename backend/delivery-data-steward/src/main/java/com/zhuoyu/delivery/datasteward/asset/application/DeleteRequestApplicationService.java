package com.zhuoyu.delivery.datasteward.asset.application;

import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.DeleteRequestCreateRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.DeleteRequestResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.QuarantineRecordResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AgentApiKeyRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetDeleteRequestRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetQuarantineRecordRepository;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeleteRequestApplicationService {

    private final AssetDeleteRequestRepository deleteRequestRepository;
    private final AssetQuarantineRecordRepository quarantineRepository;
    private final BimAssetRepository bimAssetRepository;
    private final AgentApiKeyRepository agentApiKeyRepository;
    private final EventApplicationService eventApplicationService;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public DeleteRequestApplicationService(
        AssetDeleteRequestRepository deleteRequestRepository,
        AssetQuarantineRecordRepository quarantineRepository,
        BimAssetRepository bimAssetRepository,
        AgentApiKeyRepository agentApiKeyRepository,
        EventApplicationService eventApplicationService,
        NamedParameterJdbcTemplate jdbcTemplate
    ) {
        this.deleteRequestRepository = deleteRequestRepository;
        this.quarantineRepository = quarantineRepository;
        this.bimAssetRepository = bimAssetRepository;
        this.agentApiKeyRepository = agentApiKeyRepository;
        this.eventApplicationService = eventApplicationService;
        this.jdbcTemplate = jdbcTemplate;
    }

    // ===== create delete request =====

    @Transactional
    public DeleteRequestResponse createRequest(Long userId, DeleteRequestCreateRequest request) {
        requireProjectAccess(userId, request.projectId());

        // Verify file exists and belongs to the project
        List<FileAssetResponse> files = bimAssetRepository.listFileById(userId, request.fileId());
        if (files.isEmpty() || !files.getFirst().projectId().equals(request.projectId())) {
            throw new BusinessException("FILE_NOT_FOUND", "文件不存在或不属于该项目", HttpStatus.NOT_FOUND);
        }

        String deleteType = request.deleteType();
        if (!"LOGICAL".equals(deleteType)) {
            throw new BusinessException("DELETE_TYPE_INVALID",
                "只允许逻辑删除；平台不会移动或删除 NAS 文件。", HttpStatus.BAD_REQUEST);
        }

        String requestNo = deleteRequestRepository.generateRequestNo();
        Long drId = deleteRequestRepository.insert(requestNo, request.projectId(),
            request.fileId(), deleteType, request.reason(), "USER", userId);

        eventApplicationService.record("DELETE_REQUEST", request.projectId(), "DELETE_REQUEST",
            String.valueOf(drId), "delete.request", userId, "API",
            "提交删除申请: type=" + deleteType + " file=" + request.fileId(), null);

        return deleteRequestRepository.findById(drId).orElseThrow();
    }

    // ===== list / get =====

    public List<DeleteRequestResponse> listRequests(Long userId, Long projectId, String status) {
        requireProjectAccess(userId, projectId);
        return deleteRequestRepository.listByProject(projectId, status);
    }

    public DeleteRequestResponse getRequest(Long userId, Long requestId) {
        DeleteRequestResponse dr = deleteRequestRepository.findById(requestId)
            .orElseThrow(() -> new BusinessException("DELETE_REQUEST_NOT_FOUND",
                "删除申请不存在", HttpStatus.NOT_FOUND));
        requireProjectAccess(userId, dr.projectId());
        return dr;
    }

    // ===== approve =====

    @Transactional
    public DeleteRequestResponse approve(Long userId, Long requestId) {
        DeleteRequestResponse dr = validateTransition(requestId, "PENDING");
        requireProjectAccess(userId, dr.projectId());

        // Cannot approve own request
        if ("USER".equals(dr.requestedByType()) && dr.requestedBy().equals(userId)) {
            throw new BusinessException("DELETE_APPROVAL_SELF_FORBIDDEN",
                "不能审批自己提交的删除申请", HttpStatus.FORBIDDEN);
        }
        if ("AGENT".equals(dr.requestedByType())) {
            // requested_by is apiKeyId; check if the key's creator matches approver
            var keyOpt = agentApiKeyRepository.findById(dr.requestedBy());
            if (keyOpt.isPresent() && keyOpt.get().createdBy().equals(userId)) {
                throw new BusinessException("DELETE_APPROVAL_SELF_FORBIDDEN",
                    "不能审批自己 Agent 提交的删除申请", HttpStatus.FORBIDDEN);
            }
        }

        if (!deleteRequestRepository.approve(requestId, userId)) {
            throw new BusinessException("DELETE_REQUEST_STATUS_INVALID",
                "删除申请状态不允许审批", HttpStatus.BAD_REQUEST);
        }

        eventApplicationService.record("DELETE_APPROVAL", dr.projectId(), "DELETE_REQUEST",
            String.valueOf(requestId), "delete.approve", userId, "API",
            "审批通过删除申请: " + dr.requestNo(), null);

        return deleteRequestRepository.findById(requestId).orElseThrow();
    }

    // ===== reject =====

    @Transactional
    public DeleteRequestResponse reject(Long userId, Long requestId) {
        DeleteRequestResponse dr = validateTransition(requestId, "PENDING");
        requireProjectAccess(userId, dr.projectId());

        if (!deleteRequestRepository.reject(requestId, userId)) {
            throw new BusinessException("DELETE_REQUEST_STATUS_INVALID",
                "删除申请状态不允许驳回", HttpStatus.BAD_REQUEST);
        }

        eventApplicationService.record("DELETE_APPROVAL", dr.projectId(), "DELETE_REQUEST",
            String.valueOf(requestId), "delete.reject", userId, "API",
            "驳回删除申请: " + dr.requestNo(), null);

        return deleteRequestRepository.findById(requestId).orElseThrow();
    }

    // ===== execute (logical or physical) =====

    @Transactional
    public DeleteRequestResponse executeRequest(Long userId, Long requestId) {
        DeleteRequestResponse dr = validateTransition(requestId, "APPROVED");
        requireProjectAccess(userId, dr.projectId());

        if ("LOGICAL".equals(dr.deleteType())) {
            return executeLogicalDelete(userId, dr);
        } else {
            return executePhysicalQuarantine(userId, dr);
        }
    }

    private DeleteRequestResponse executeLogicalDelete(Long userId, DeleteRequestResponse dr) {
        // Logically delete: mark platform record as deleted, DO NOT touch NAS files
        jdbcTemplate.update("""
            UPDATE data_file_resources
            SET deleted = 1, delete_token = id, updated_by = :userId
            WHERE id = :fileId AND deleted = 0
            """, new MapSqlParameterSource()
            .addValue("fileId", dr.fileId())
            .addValue("userId", userId));

        deleteRequestRepository.markExecuted(dr.id(), userId, null);

        eventApplicationService.record("DELETE_LOGICAL", dr.projectId(), "FILE_RESOURCE",
            String.valueOf(dr.fileId()), "delete.logical", userId, "API",
            "逻辑删除文件: fileId=" + dr.fileId() + " request=" + dr.requestNo(), null);

        return deleteRequestRepository.findById(dr.id()).orElseThrow();
    }

    private DeleteRequestResponse executePhysicalQuarantine(Long userId, DeleteRequestResponse dr) {
        throw nasSourceMutationForbidden();
    }

    // ===== quarantine queries =====

    public List<QuarantineRecordResponse> listQuarantineRecords(Long userId, Long projectId, String status) {
        requireProjectAccess(userId, projectId);
        return quarantineRepository.listByProject(projectId, status);
    }

    public QuarantineRecordResponse getQuarantineRecord(Long userId, Long id) {
        QuarantineRecordResponse qr = quarantineRepository.findById(id)
            .orElseThrow(() -> new BusinessException("QUARANTINE_RECORD_NOT_FOUND",
                "回收站记录不存在", HttpStatus.NOT_FOUND));
        requireProjectAccess(userId, qr.projectId());
        return qr;
    }

    // ===== restore from quarantine =====

    @Transactional
    public QuarantineRecordResponse restoreQuarantine(Long userId, Long quarantineId) {
        QuarantineRecordResponse qr = quarantineRepository.findById(quarantineId)
            .orElseThrow(() -> new BusinessException("QUARANTINE_RECORD_NOT_FOUND",
                "回收站记录不存在", HttpStatus.NOT_FOUND));
        requireProjectAccess(userId, qr.projectId());

        throw nasSourceMutationForbidden();
    }

    // ===== permanent delete from quarantine =====

    @Transactional
    public QuarantineRecordResponse permanentDelete(Long userId, Long quarantineId) {
        QuarantineRecordResponse qr = quarantineRepository.findById(quarantineId)
            .orElseThrow(() -> new BusinessException("QUARANTINE_RECORD_NOT_FOUND",
                "回收站记录不存在", HttpStatus.NOT_FOUND));
        requireProjectAccess(userId, qr.projectId());

        throw nasSourceMutationForbidden();
    }

    // ===== helpers =====

    private void requireProjectAccess(Long userId, Long projectId) {
        List<?> projects = bimAssetRepository.listProjects(userId, null);
        boolean hasAccess = projects.stream()
            .anyMatch(p -> ((com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.AssetProjectResponse) p).projectId().equals(projectId));
        if (!hasAccess) {
            throw new BusinessException("ASSET_PROJECT_ACCESS_DENIED",
                "无权访问该项目", HttpStatus.FORBIDDEN);
        }
    }

    private BusinessException nasSourceMutationForbidden() {
        return new BusinessException(
            "NAS_SOURCE_MUTATION_FORBIDDEN",
            "NAS 仅作为动态来源；平台不会移动、删除、恢复或重命名 NAS 文件。",
            HttpStatus.PRECONDITION_FAILED);
    }

    private DeleteRequestResponse validateTransition(Long requestId, String expectedStatus) {
        DeleteRequestResponse dr = deleteRequestRepository.findById(requestId)
            .orElseThrow(() -> new BusinessException("DELETE_REQUEST_NOT_FOUND",
                "删除申请不存在", HttpStatus.NOT_FOUND));
        if (!expectedStatus.equals(dr.status())) {
            throw new BusinessException("DELETE_REQUEST_STATUS_INVALID",
                "删除申请状态不允许此操作: " + dr.status(), HttpStatus.BAD_REQUEST);
        }
        return dr;
    }
}
