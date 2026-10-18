package com.zhuoyu.delivery.mobile.upload;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadApplicationService;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDtos.FieldUploadResponse;
import com.zhuoyu.delivery.mobile.config.MobileFeatureGate;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.mobile.upload.MobileUploadDtos.UploadDto;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/mobile/v1/projects/{projectId}/uploads")
public class MobileUploadController {

    public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final MobileFeatureGate features;
    private final MobilePrincipalAccessor principals;
    private final FieldUploadApplicationService uploads;

    public MobileUploadController(
        MobileFeatureGate features,
        MobilePrincipalAccessor principals,
        FieldUploadApplicationService uploads
    ) {
        this.features = features;
        this.principals = principals;
        this.uploads = uploads;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<UploadDto> upload(
        @PathVariable Long projectId,
        @RequestHeader(IDEMPOTENCY_HEADER) String idempotencyKey,
        @RequestPart("file") MultipartFile file,
        @RequestParam String batchId,
        @RequestParam int batchSize,
        @RequestParam int batchIndex,
        @RequestParam(name = "originalFileName", required = false) String originalFileName,
        @RequestParam(name = "description", required = false) String description
    ) {
        features.requireUpload();
        Long userId = principals.requireCurrent().principal().userId();
        return ApiResponse.success(toDto(uploads.upload(
            userId,
            projectId,
            idempotencyKey,
            batchId,
            batchSize,
            batchIndex,
            file,
            originalFileName,
            description
        )));
    }

    @GetMapping("/{uploadId}")
    public ApiResponse<UploadDto> status(
        @PathVariable Long projectId,
        @PathVariable Long uploadId
    ) {
        features.requireUpload();
        Long userId = principals.requireCurrent().principal().userId();
        return ApiResponse.success(
            toDto(uploads.status(userId, projectId, uploadId))
        );
    }

    private UploadDto toDto(FieldUploadResponse response) {
        UploadState state = UploadState.valueOf(response.state().name());
        return new UploadDto(
            String.valueOf(response.uploadId()),
            response.fileId(),
            response.safeName(),
            state,
            progress(state),
            state == UploadState.REJECTED ? response.message() : null,
            response.createdAt(),
            response.updatedAt()
        );
    }

    private int progress(UploadState state) {
        return switch (state) {
            case UPLOADING -> 25;
            case SCANNING, AVAILABLE, REJECTED -> 100;
        };
    }
}
